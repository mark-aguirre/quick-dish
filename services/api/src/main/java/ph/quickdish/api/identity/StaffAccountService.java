package ph.quickdish.api.identity;

import java.util.Objects;
import java.util.Optional;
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

    StaffAccountService(StaffUserRepository users, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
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

    /** Returns the account when it exists in the restaurant and the password matches its hash. */
    @Transactional(readOnly = true)
    public Optional<StaffAccount> verifyPassword(TenantId tenantId, String email, String rawPassword) {
        Objects.requireNonNull(tenantId, "tenantId");
        if (rawPassword == null) {
            return Optional.empty();
        }
        return users.findByRestaurantIdAndEmail(tenantId.value(), StaffUser.normalizeEmail(email))
                .filter(user -> passwordEncoder.matches(rawPassword, user.getPasswordHash()))
                .map(StaffAccount::from);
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