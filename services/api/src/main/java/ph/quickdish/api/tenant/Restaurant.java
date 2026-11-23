package ph.quickdish.api.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import ph.quickdish.api.common.tenant.TenantId;

/** A restaurant: the tenant. Its id is the tenant key of every tenant-owned row. */
@Entity
@Table(name = "restaurants")
public class Restaurant {

    private static final Pattern SLUG = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");
    private static final int SLUG_MIN = 3;
    private static final int SLUG_MAX = 63;
    private static final int NAME_MAX = 120;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, updatable = false, length = SLUG_MAX)
    private String slug;

    @Column(nullable = false, length = NAME_MAX)
    private String name;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Restaurant() {
    }

    private Restaurant(String slug, String name) {
        this.slug = slug;
        this.name = name;
    }

    /**
     * Creates a restaurant with a normalized slug.
     *
     * @throws IllegalArgumentException when the slug or name is invalid
     */
    public static Restaurant create(String slug, String name) {
        String normalizedSlug = normalizeSlug(slug);
        // Reject non-ASCII before it can be folded: e.g. the Kelvin sign U+212A lowercases to 'k'.
        if (!slug.strip().chars().allMatch(c -> c < 0x80)
                || normalizedSlug.length() < SLUG_MIN || normalizedSlug.length() > SLUG_MAX
                || !SLUG.matcher(normalizedSlug).matches()) {
            throw new IllegalArgumentException(
                    "Slug must be 3-63 characters of lowercase letters, digits and single hyphens");
        }
        String trimmedName = Objects.requireNonNull(name, "name").strip();
        if (trimmedName.isEmpty() || trimmedName.length() > NAME_MAX
                || trimmedName.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Name must be 1-120 characters without control characters");
        }
        return new Restaurant(normalizedSlug, trimmedName);
    }

    /** The one normalization used for every slug write and lookup: trim and lowercase. */
    public static String normalizeSlug(String slug) {
        return Objects.requireNonNull(slug, "slug").strip().toLowerCase(Locale.ROOT);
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

    public UUID getId() {
        return id;
    }

    public TenantId tenantId() {
        return new TenantId(id);
    }

    public String getSlug() {
        return slug;
    }

    public String getName() {
        return name;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
