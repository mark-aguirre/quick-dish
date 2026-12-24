package ph.quickdish.api.identity;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The identity feature's application service. Other features create and look up staff through
 * it, so staff entities, repositories and password hashing stay private to identity.
 */
@Service
public class StaffAccountService {

    static final int PASSWORD_MIN = 12;
    static final int PASSWORD_MAX = 128;
    /** A terminal re-entry code as the contract declares it: 4 to 12 digits, nothing else. */
    private static final Pattern TERMINAL_CODE = Pattern.compile("^[0-9]{4,12}$");
    private static final String[] ADMIN_ROLES = {"ADMIN"};
    private static final Set<StaffRole> DEMO_VISITOR_ROLES =
            Set.of(StaffRole.DEMO, StaffRole.CASHIER, StaffRole.KITCHEN);
    private static final String DEMO_ROLE_CONFLICT =
            "An account with that email already exists and is not the demo visitor.";

    private final StaffUserRepository users;
    private final PasswordEncoder passwordEncoder;

    /** Verified against when the account does not exist, so a missing account costs the same as a wrong password. */
    private final String decoyHash;

    StaffAccountService(StaffUserRepository users, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.decoyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /**
     * Normalizes an email exactly as it will be stored (trimmed, lowercased with the root locale)
     * and validates it.
     *
     * @throws IllegalArgumentException when the email is not acceptable
     */
    public String normalizeEmail(String email) {
        return StaffUser.validatedEmail(email);
    }

    /**
     * Creates the first administrator of a restaurant, joining the caller's transaction. The
     * password is checked against the policy, hashed with Argon2id, and never stored or logged in
     * plaintext.
     *
     * @throws IllegalArgumentException when the email, display name or password is not acceptable;
     *         the message never contains the password
     */
    @Transactional
    public StaffAccount createInitialAdmin(TenantId tenantId, String email, String displayName, String rawPassword) {
        requireAcceptablePassword(rawPassword);
        StaffUser admin = StaffUser.create(tenantId, email, displayName, passwordEncoder.encode(rawPassword),
                ADMIN_ROLES);
        return StaffAccount.from(users.save(admin));
    }

    /**
     * Creates or updates the one public demo visitor of a restaurant, joining the caller's transaction. It exists
     * because neither existing path can produce this account: provisioning creates an {@code ADMIN}, and inviting
     * a member leaves them with no password until they follow a mailed link, so nobody could sign a stranger in.
     *
     * <p>Idempotent by email: a second call with the same address sets the password again and leaves the member
     * active with the role set the requested {@link DemoExperience} names — {@code [DEMO]}, {@code [DEMO,
     * CASHIER]} or {@code [DEMO, KITCHEN]} — so re-running the seed converges instead of failing, and switching
     * a visitor from one experience to another is the same call. The role set is chosen from that fixed list
     * here and is never read from a request, which is what keeps this route from being a way to mint an
     * administrator; a second role widens only which console areas the visitor is offered, because
     * {@link StaffPermissions#of(java.util.Collection)} clamps any role set containing {@code DEMO} back to
     * {@link StaffPermissions#DEMO_GRANTED}.
     *
     * @throws ApiProblemException 409 {@code demo-visitor-conflict} when an account with that email already
     *         exists and is not a demo visitor; the operator must pick another address rather than have a real
     *         member silently turned into a read-only visitor
     * @throws IllegalArgumentException when the email, display name or password is not acceptable; the message
     *         never contains the password
     */
    @Transactional
    public StaffAccount upsertDemoVisitor(
            TenantId tenantId, String email, String displayName, String rawPassword, DemoExperience experience) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(experience, "experience");
        String normalized = normalizeEmail(email);
        String passwordHash = hash(rawPassword);
        String[] roles = experience.roleNames();
        Optional<StaffUser> existing = users.findByRestaurantIdAndEmail(tenantId.value(), normalized);
        if (existing.isEmpty()) {
            return StaffAccount.from(
                    users.save(StaffUser.create(tenantId, normalized, displayName, passwordHash, roles)));
        }
        StaffUser member = existing.get();
        if (!isDemoVisitor(member.getRoles())) {
            throw new ApiProblemException(HttpStatus.CONFLICT, DEMO_ROLE_CONFLICT, "demo-visitor-conflict");
        }
        member.replaceRoles(roles);
        // Also returns a previously deactivated visitor to ACTIVE, which is what makes a re-run converge.
        member.setPassword(passwordHash);
        return StaffAccount.from(users.save(member));
    }

    /**
     * True when this stored role set is one a demo visitor can hold: {@code DEMO} is present and nothing beyond
     * the roles an experience may add. A real member's account never passes, so it still raises the conflict.
     */
    private static boolean isDemoVisitor(String[] roles) {
        boolean hasDemo = false;
        for (String role : roles) {
            Optional<StaffRole> parsed = StaffRole.parse(role);
            if (parsed.isEmpty() || !DEMO_VISITOR_ROLES.contains(parsed.get())) {
                return false;
            }
            hasDemo |= parsed.get() == StaffRole.DEMO;
        }
        return hasDemo;
    }

    /**
     * Returns the account when it exists in the restaurant, is active, and the password matches its hash.
     * A missing account, a wrong password, an account that has no password yet and a deactivated account are
     * indistinguishable to the caller, and all of them spend one password verification, so the three cases also
     * cost the same time.
     */
    @Transactional(readOnly = true)
    public Optional<StaffAccount> verifyPassword(TenantId tenantId, String email, String rawPassword) {
        Objects.requireNonNull(tenantId, "tenantId");
        if (rawPassword == null) {
            return Optional.empty();
        }
        Optional<StaffUser> user = users.findByRestaurantIdAndEmail(tenantId.value(), StaffUser.normalizeEmail(email));
        if (user.isEmpty() || !user.get().hasPassword()) {
            passwordEncoder.matches(rawPassword, decoyHash);
            return Optional.empty();
        }
        boolean passwordMatches = passwordEncoder.matches(rawPassword, user.get().getPasswordHash());
        return passwordMatches && user.get().isActive() ? user.map(StaffAccount::from) : Optional.empty();
    }

    /**
     * Hashes a password with Argon2id after checking it against the policy, so the policy and the hashing stay in
     * this one class.
     *
     * @throws IllegalArgumentException when the password is not acceptable; the message never contains it
     */
    public String hash(String rawPassword) {
        requireAcceptablePassword(rawPassword);
        return passwordEncoder.encode(rawPassword);
    }

    /**
     * Checks a password against the policy without hashing it.
     *
     * @throws IllegalArgumentException when the password is not acceptable; the message never contains it
     */
    public static void requireAcceptable(String password) {
        requireAcceptablePassword(password);
    }

    /**
     * Hashes a terminal re-entry code with the same Argon2id encoder a password uses, under the code's own
     * policy: 4 to 12 digits, which is what a PIN pad and a badge reader produce. It is a short code on purpose
     * and is held to the password policy nowhere, because it signs nobody in — it only proves that the member the
     * session already names is still the one standing at the terminal.
     *
     * @throws IllegalArgumentException when the code is not 4 to 12 digits; the message never contains it
     */
    public String hashTerminalCode(String code) {
        if (code == null || !TERMINAL_CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("A terminal code must be 4 to 12 digits");
        }
        return passwordEncoder.encode(code);
    }

    /** Whether a typed terminal code matches a stored digest. Neither value is logged. */
    public boolean matchesTerminalCode(String code, String digest) {
        return code != null && digest != null && passwordEncoder.matches(code, digest);
    }

    /**
     * Spends one verification against a decoy, so a member with no code set costs the same time as one with the
     * wrong code — the same trick {@link #verifyPassword} uses for an account that does not exist.
     */
    public void spendDecoyVerification(String code) {
        passwordEncoder.matches(code == null ? "" : code, decoyHash);
    }

    private static void requireAcceptablePassword(String password) {
        boolean acceptable = password != null
                && password.length() >= PASSWORD_MIN
                && password.length() <= PASSWORD_MAX
                && !password.isBlank()
                && password.chars().noneMatch(Character::isISOControl);
        if (!acceptable) {
            throw new IllegalArgumentException("Password must be %d-%d characters with no control characters"
                    .formatted(PASSWORD_MIN, PASSWORD_MAX));
        }
    }
}