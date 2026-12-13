package ph.quickdish.api.identity;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The identity feature's application service. Other features create and look up staff through
 * it, so staff entities, repositories and password hashing stay private to identity.
 */
@Service
public class StaffAccountService {

    static final int PASSWORD_MIN = 12;
    static final int PASSWORD_MAX = 128;
    private static final String[] ADMIN_ROLES = {"ADMIN"};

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