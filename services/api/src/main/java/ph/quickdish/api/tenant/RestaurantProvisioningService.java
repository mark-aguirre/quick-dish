package ph.quickdish.api.tenant;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.identity.StaffAccount;
import ph.quickdish.api.identity.StaffAccountService;

/**
 * Creates a restaurant and its first {@code ADMIN} in one transaction. The identity feature owns
 * the staff entity, password policy and Argon2id hashing; this service only calls its application
 * service.
 *
 * <p>Provisioning is idempotent per key. The first request for a key creates the tenant; the same
 * key with the same request returns that tenant again (no second admin); the same key with a
 * different request is a conflict. The password is never stored by the ledger: a replay proves it
 * is the same request by verifying it against the created admin's hash.
 */
@Service
public class RestaurantProvisioningService {

    private static final Logger LOG = LoggerFactory.getLogger(RestaurantProvisioningService.class);
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{8,128}");
    private static final String KEY_CONFLICT = "The idempotency key was already used for a different request.";
    private static final String SLUG_CONFLICT = "A restaurant with this slug already exists.";

    private final RestaurantRepository restaurants;
    private final StaffAccountService accounts;
    private final ProvisioningLedger ledger;

    RestaurantProvisioningService(
            RestaurantRepository restaurants, StaffAccountService accounts, ProvisioningLedger ledger) {
        this.restaurants = restaurants;
        this.accounts = accounts;
        this.ledger = ledger;
    }

    /**
     * Provisions a restaurant and its first administrator, or replays an earlier identical request.
     *
     * @throws InvalidProvisioningRequestException when any field fails validation (nothing is stored)
     * @throws ProvisioningConflictException when the slug is taken or the key was used for another request
     */
    @Transactional
    public ProvisionedRestaurant provision(ProvisionRestaurantCommand command) {
        Objects.requireNonNull(command, "command");
        String key = requireIdempotencyKey(command.idempotencyKey());
        Restaurant draft;
        String email;
        String displayName;
        try {
            draft = Restaurant.create(command.slug(), command.name());
            email = accounts.normalizeEmail(command.adminEmail());
            displayName = Objects.requireNonNull(command.adminDisplayName(), "adminDisplayName").strip();
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new InvalidProvisioningRequestException(clientMessage(e));
        }
        String fingerprint = fingerprint(draft.getSlug(), draft.getName(), email, displayName);

        if (!ledger.tryClaim(key, fingerprint)) {
            return replay(key, fingerprint, email, command.adminPassword());
        }
        return create(key, draft, email, displayName, command.adminPassword());
    }

    private ProvisionedRestaurant create(
            String key, Restaurant draft, String email, String displayName, String password) {
        if (restaurants.findBySlug(draft.getSlug()).isPresent()) {
            throw new ProvisioningConflictException(SLUG_CONFLICT);
        }
        Restaurant restaurant;
        try {
            restaurant = restaurants.saveAndFlush(draft);
        } catch (DataIntegrityViolationException e) {
            // Lost a race for the slug against a request with another idempotency key.
            throw new ProvisioningConflictException(SLUG_CONFLICT);
        }
        StaffAccount admin;
        try {
            admin = accounts.createInitialAdmin(restaurant.tenantId(), email, displayName, password);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new InvalidProvisioningRequestException(clientMessage(e));
        }
        ledger.complete(key, restaurant.getId());
        LOG.info("Provisioned restaurant id={} slug={} adminId={}", restaurant.getId(), restaurant.getSlug(),
                admin.id());
        return new ProvisionedRestaurant(
                restaurant.getId(), restaurant.getSlug(), restaurant.getName(), restaurant.isActive(), admin, false);
    }

    private ProvisionedRestaurant replay(String key, String fingerprint, String email, String password) {
        ProvisioningLedger.Entry entry = ledger.find(key).orElseThrow(
                () -> new IllegalStateException("Provisioning ledger entry vanished"));
        if (!entry.fingerprint().equals(fingerprint) || entry.restaurantId() == null) {
            throw new ProvisioningConflictException(KEY_CONFLICT);
        }
        Restaurant restaurant = restaurants.findById(entry.restaurantId())
                .orElseThrow(() -> new IllegalStateException("Provisioned restaurant is missing"));
        StaffAccount admin = accounts.verifyPassword(restaurant.tenantId(), email, password)
                .orElseThrow(() -> new ProvisioningConflictException(KEY_CONFLICT));
        LOG.info("Replayed provisioning for restaurant id={}", restaurant.getId());
        return new ProvisionedRestaurant(
                restaurant.getId(), restaurant.getSlug(), restaurant.getName(), restaurant.isActive(), admin, true);
    }

    private static String requireIdempotencyKey(String key) {
        if (key == null || !IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw new InvalidProvisioningRequestException(
                    "Idempotency-Key must be 8-128 characters: letters, digits, '.', '_', ':' or '-'.");
        }
        return key;
    }

    /** Domain messages are written for clients; a bare null check carries none, so give it one. */
    private static String clientMessage(RuntimeException e) {
        return e instanceof IllegalArgumentException && e.getMessage() != null
                ? e.getMessage()
                : "Slug, name, admin email and admin display name are required.";
    }

    private static String fingerprint(String... fields) {
        StringBuilder canonical = new StringBuilder();
        for (String field : fields) {
            canonical.append(field.length()).append(':').append(field).append(';');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}