package ph.quickdish.api.diningtable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import ph.quickdish.api.common.crypto.AssociatedData;
import ph.quickdish.api.common.crypto.CredentialCipher;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.RestaurantDirectory;
import ph.quickdish.api.tenant.RestaurantDirectory.RestaurantIdentity;

/**
 * Issues, protects and resolves the opaque scene tokens behind table QR codes.
 *
 * <p>A token is 24 random bytes (192 bits) from a {@link SecureRandom}, written as 32 Base64URL characters without
 * padding. It identifies nothing by itself: no restaurant or table id, no counter, no structure to enumerate. The
 * database keeps only its SHA-256 (for lookup) and an AES-GCM sealed copy (so staff can download the QR again). The
 * sealed copy is bound to the purpose {@code scene-token}, the restaurant and the table, so it cannot be moved to
 * another row and still decrypt.
 *
 * <p>{@link #resolve} is the only way a public request becomes a tenant. It is deliberately silent about
 * <em>why</em> a token failed (malformed, never issued, replaced, expired, table switched off, restaurant inactive):
 * every failure is the same empty result.
 */
@Service
public class SceneTokenService {

    /** Length of a token in characters: 24 bytes as Base64URL without padding. */
    public static final int TOKEN_LENGTH = 32;

    static final String PURPOSE = "scene-token";

    private static final Logger LOG = LoggerFactory.getLogger(SceneTokenService.class);
    private static final int TOKEN_BYTES = 24;
    private static final int MAX_ISSUE_ATTEMPTS = 5;

    private final JdbcClient jdbc;
    private final CredentialCipher cipher;
    private final RestaurantDirectory restaurants;
    private final Clock clock;
    private final RandomGenerator random;

    @Autowired
    SceneTokenService(JdbcClient jdbc, CredentialCipher cipher, RestaurantDirectory restaurants, Clock clock) {
        this(jdbc, cipher, restaurants, clock, new SecureRandom());
    }

    /** For tests that need a scripted source of randomness. */
    SceneTokenService(JdbcClient jdbc, CredentialCipher cipher, RestaurantDirectory restaurants, Clock clock,
            RandomGenerator random) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.restaurants = restaurants;
        this.clock = clock;
        this.random = random;
    }

    /**
     * Generates a token no table currently holds. A collision (never expected with 192 random bits) is discarded and
     * a fresh token drawn; the database's unique constraint on the hash remains the final guard against a race.
     *
     * @throws IllegalStateException when every attempt collided, which means the random source is broken
     */
    public SceneToken issue() {
        for (int attempt = 1; attempt <= MAX_ISSUE_ATTEMPTS; attempt++) {
            byte[] bytes = new byte[TOKEN_BYTES];
            random.nextBytes(bytes);
            String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            byte[] hash = hash(value);
            if (!hashInUse(hash)) {
                return new SceneToken(value, hash);
            }
            LOG.warn("Scene token collision discarded attempt={}", attempt);
        }
        throw new IllegalStateException("Could not issue a unique scene token");
    }

    /**
     * Finds the table a scene token opens.
     *
     * @param scene the value from the public URL; anything, including null
     * @return the table when the token is well formed, currently issued, not expired, its table is active and its
     *         restaurant is active; otherwise empty
     */
    public Optional<TableResolution> resolve(String scene) {
        return find(scene)
                .filter(Row::tableActive)
                .filter(Row::orderingEnabled)
                .filter(this::current)
                .flatMap(this::resolution);
    }

    /** A valid, current token whose chair alone is disabled; used only for friendly guest guidance. */
    public Optional<TableResolution> resolveDisabled(String scene) {
        return find(scene)
                .filter(Row::tableActive)
                .filter(row -> !row.orderingEnabled())
                .filter(this::current)
                .flatMap(this::resolution);
    }

    private Optional<Row> find(String scene) {
        if (!isWellFormed(scene)) {
            return Optional.empty();
        }
        return jdbc.sql("select c.id as chair_id, c.table_id, c.restaurant_id, t.label as table_label, "
                        + "c.label as chair_label, t.active as table_active, c.ordering_enabled, c.archived_at, "
                        + "c.scene_token_expires_at "
                        + "from dining_chairs c join dining_tables t "
                        + "on t.restaurant_id = c.restaurant_id and t.id = c.table_id "
                        + "where c.scene_token_hash = :hash")
                .param("hash", hash(scene))
                .query((rs, row) -> new Row(
                        rs.getObject("chair_id", UUID.class),
                        rs.getObject("table_id", UUID.class),
                        rs.getObject("restaurant_id", UUID.class),
                        rs.getString("table_label"),
                        rs.getString("chair_label"),
                        rs.getBoolean("table_active"),
                        rs.getBoolean("ordering_enabled"),
                        rs.getObject("archived_at", OffsetDateTime.class),
                        rs.getObject("scene_token_expires_at", OffsetDateTime.class)))
                .optional();
    }

    private boolean current(Row row) {
        return row.archivedAt() == null && (row.expiresAt() == null || row.expiresAt().toInstant().isAfter(now()));
    }

    private Optional<TableResolution> resolution(Row row) {
        return identityOf(row).map(identity -> new TableResolution(
                new TenantId(row.restaurantId()), row.tableId(), row.tableLabel(), row.chairId(),
                row.chairLabel(), row.orderingEnabled(), identity.name(), identity.slug()));
    }

    /** Seals the token for storage, bound to its restaurant and table. */
    EncryptedValue seal(SceneToken token, TenantId tenant, UUID tableId) {
        return cipher.encrypt(token.value(), context(tenant, tableId));
    }

    /**
     * Recovers the token text of a table (for QR download).
     *
     * @throws ph.quickdish.api.common.crypto.CredentialCipherException when the value was tampered with or belongs
     *         to another restaurant or table
     */
    String open(EncryptedValue sealed, TenantId tenant, UUID tableId) {
        return cipher.decrypt(sealed, context(tenant, tableId));
    }

    /** SHA-256 of the token text; the only form in which a token is compared. */
    static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    /** True for exactly 32 URL-safe Base64 characters; everything else cannot be an issued token. */
    static boolean isWellFormed(String scene) {
        if (scene == null || scene.length() != TOKEN_LENGTH) {
            return false;
        }
        for (int i = 0; i < TOKEN_LENGTH; i++) {
            char c = scene.charAt(i);
            boolean urlSafe = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_';
            if (!urlSafe) {
                return false;
            }
        }
        return true;
    }

    private static AssociatedData context(TenantId tenant, UUID tableId) {
        return AssociatedData.forSubject(PURPOSE, Objects.requireNonNull(tenant, "tenant").value(), tableId);
    }

    private boolean hashInUse(byte[] hash) {
        return jdbc.sql("select exists (select 1 from dining_chairs where scene_token_hash = :hash "
                        + "union all select 1 from dining_tables where scene_token_hash = :hash)")
                .param("hash", hash)
                .query(Boolean.class)
                .single();
    }

    private Optional<RestaurantIdentity> identityOf(Row row) {
        return restaurants.findActiveIdentity(new TenantId(row.restaurantId()));
    }

    private Instant now() {
        return clock.instant();
    }

    private record Row(
            UUID chairId,
            UUID tableId,
            UUID restaurantId,
            String tableLabel,
            String chairLabel,
            boolean tableActive,
            boolean orderingEnabled,
            OffsetDateTime archivedAt,
            OffsetDateTime expiresAt) {
    }
}
