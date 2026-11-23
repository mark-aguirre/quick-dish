package ph.quickdish.api.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * A staff member of exactly one restaurant. The restaurant is held as a plain id, not an
 * association, so the identity feature never depends on the tenant feature's entity.
 */
@Entity
@Table(name = "staff_users")
public class StaffUser implements TenantScoped {

    private static final int EMAIL_MAX = 254;
    private static final int EMAIL_LOCAL_MAX = 64;
    private static final int DISPLAY_NAME_MAX = 120;
    private static final String EMAIL_ATOM = "[a-z0-9!#$%&'*+/=?^_`{|}~-]+";
    private static final String DOMAIN_LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
    private static final Pattern EMAIL_SHAPE = Pattern.compile(
            EMAIL_ATOM + "(?:\\." + EMAIL_ATOM + ")*@" + DOMAIN_LABEL + "(?:\\." + DOMAIN_LABEL + ")+");

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(nullable = false, length = EMAIL_MAX)
    private String email;

    @Column(name = "display_name", nullable = false, length = DISPLAY_NAME_MAX)
    private String displayName;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "text[]")
    private String[] roles;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected StaffUser() {
    }

    private StaffUser(UUID restaurantId, String email, String displayName, String passwordHash, String[] roles) {
        this.restaurantId = restaurantId;
        this.email = email;
        this.displayName = displayName;
        this.passwordHash = passwordHash;
        this.roles = roles;
    }

    /**
     * Creates a staff user for the given restaurant with a normalized email.
     *
     * @param passwordHash an already-hashed password; plaintext is never accepted here
     * @param roles role names; the database restricts them to ADMIN and KITCHEN
     */
    public static StaffUser create(
            TenantId tenantId, String email, String displayName, String passwordHash, String[] roles) {
        Objects.requireNonNull(tenantId, "tenantId");
        String normalizedEmail = validatedEmail(email);
        String name = Objects.requireNonNull(displayName, "displayName").strip();
        if (name.isEmpty() || name.length() > DISPLAY_NAME_MAX || name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Display name must be 1-120 characters without control characters");
        }
        if (Objects.requireNonNull(passwordHash, "passwordHash").isBlank()) {
            throw new IllegalArgumentException("Password hash is required");
        }
        if (Objects.requireNonNull(roles, "roles").length == 0) {
            throw new IllegalArgumentException("At least one role is required");
        }
        return new StaffUser(tenantId.value(), normalizedEmail, name, passwordHash, roles.clone());
    }

    /** The one normalization used for every email write and lookup: trim and lowercase. */
    public static String normalizeEmail(String email) {
        return Objects.requireNonNull(email, "email").strip().toLowerCase(Locale.ROOT);
    }

    /**
     * Normalizes an email with {@link #normalizeEmail(String)} and validates the result. Accepted
     * emails are printable ASCII with a dotted domain, so control characters, whitespace of any kind,
     * invisible format characters and look-alike letters are rejected rather than stored.
     *
     * @throws IllegalArgumentException when the email is not acceptable
     */
    public static String validatedEmail(String email) {
        String normalized = normalizeEmail(email);
        int at = normalized.indexOf('@');
        if (normalized.length() > EMAIL_MAX || at < 1 || at > EMAIL_LOCAL_MAX
                || !EMAIL_SHAPE.matcher(normalized).matches()) {
            throw new IllegalArgumentException("Email is not valid");
        }
        return normalized;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    public UUID getId() {
        return id;
    }

    public UUID getRestaurantId() {
        return restaurantId;
    }

    public String getEmail() {
        return email;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String[] getRoles() {
        return Arrays.copyOf(roles, roles.length);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
