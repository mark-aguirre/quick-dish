package ph.quickdish.api.identity;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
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
    private static final String[] ADMIN_ROLES = {"ADMIN"};
    private static final String[] DEMO_ROLES = {StaffRole.DEMO.name()};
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
     * active with roles exactly {@code [DEMO]}, so re-running the seed converges instead of failing. The role set
     * is fixed here and is never read from a request, which is what keeps this route from being a way to mint an
     * administrator.
     *
     * @throws ApiProblemException 409 {@code demo-visitor-conflict} when an account with that email already
     *         exists and holds any role other than {@code DEMO}; the operator must pick another address rather
     *         than have a real member silently turned into a read-only visitor
     * @throws IllegalArgumentException when the email, display name or password is not acceptable; the message
     *         never contains the password
     */
    @Transactional
    public StaffAccount upsertDemoVisitor(TenantId tenantId, String email, String displayName, String rawPassword) {
        Objects.requireNonNull(tenantId, "tenantId");
        String normalized = normalizeEmail(email);
        String passwordHash = hash(rawPassword);
        Optional<StaffUser> existing = users.findByRestaurantIdAndEmail(tenantId.value(), normalized);
        if (existing.isEmpty()) {
            return StaffAccount.from(
                    users.save(StaffUser.create(tenantId, normalized, displayName, passwordHash, DEMO_ROLES)));
        }
        StaffUser member = existing.get();
        if (!isDemoOnly(member.getRoles())) {
            throw new ApiProblemException(HttpStatus.CONFLICT, DEMO_ROLE_CONFLICT, "demo-visitor-conflict");
        }
        member.replaceRoles(DEMO_ROLES);
        // Also returns a previously deactivated visitor to ACTIVE, which is what makes a re-run converge.
        member.setPassword(passwordHash);
        return StaffAccount.from(users.save(member));
    }

    private static boolean isDemoOnly(String[] roles) {
        return roles.length == 1 && StaffRole.DEMO.name().equals(roles[0]);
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