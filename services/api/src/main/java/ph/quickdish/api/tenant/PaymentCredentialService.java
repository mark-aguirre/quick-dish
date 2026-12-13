package ph.quickdish.api.tenant;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.crypto.CredentialCipher;
import ph.quickdish.api.common.crypto.EncryptedValue;

/**
 * Stores a restaurant's PayMongo credentials encrypted at rest. Writing replaces the stored set
 * for that environment (rotation); nothing secret is ever returned or logged.
 */
@Service
public class PaymentCredentialService {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentCredentialService.class);
    private static final Pattern SECRET_KEY_BODY = Pattern.compile("[A-Za-z0-9_]{16,200}");
    private static final Pattern WEBHOOK_ENDPOINT_ID = Pattern.compile("hook_[A-Za-z0-9]{3,59}");
    private static final Pattern WEBHOOK_SECRET = Pattern.compile("[\\x21-\\x7E]{8,200}");

    private final RestaurantRepository restaurants;
    private final RestaurantPaymentCredentialRepository credentials;
    private final CredentialCipher cipher;

    PaymentCredentialService(RestaurantRepository restaurants, RestaurantPaymentCredentialRepository credentials,
            CredentialCipher cipher) {
        this.restaurants = restaurants;
        this.credentials = credentials;
        this.cipher = cipher;
    }

    /**
     * Encrypts and stores the credentials for the restaurant and environment, replacing any earlier set.
     *
     * @throws InvalidProvisioningRequestException when a field is invalid (the message never echoes a secret)
     * @throws RestaurantNotFoundException when the restaurant does not exist
     * @throws ProvisioningConflictException when the same credentials were changed concurrently
     */
    @Transactional
    public PaymentCredentialSummary store(StorePaymentCredentialsCommand command) {
        Objects.requireNonNull(command, "command");
        UUID restaurantId = Objects.requireNonNull(command.restaurantId(), "restaurantId");
        PaymentEnvironment environment;
        List<String> methods;
        try {
            environment = PaymentEnvironment.parse(command.environment());
            requireSecretKey(command.secretKey(), environment);
            requireMatch(WEBHOOK_ENDPOINT_ID, command.webhookEndpointId(),
                    "Webhook endpoint id must look like hook_ followed by letters and digits");
            requireMatch(WEBHOOK_SECRET, command.webhookSecret(),
                    "Webhook secret must be 8-200 printable characters without spaces");
            methods = PaymentMethod.canonicalize(command.enabledMethods());
        } catch (IllegalArgumentException e) {
            throw new InvalidProvisioningRequestException(e.getMessage());
        }
        restaurants.findById(restaurantId).orElseThrow(RestaurantNotFoundException::new);

        EncryptedValue secretKey = cipher.encrypt(command.secretKey(),
                RestaurantPaymentCredential.secretKeyContext(restaurantId, environment));
        EncryptedValue webhookSecret = cipher.encrypt(command.webhookSecret(),
                RestaurantPaymentCredential.webhookSecretContext(restaurantId, environment));

        RestaurantPaymentCredential credential = credentials.findByRestaurantIdAndEnvironment(restaurantId, environment)
                .map(existing -> {
                    existing.replace(secretKey, command.webhookEndpointId(), webhookSecret, methods);
                    return existing;
                })
                .orElseGet(() -> RestaurantPaymentCredential.create(
                        restaurantId, environment, secretKey, command.webhookEndpointId(), webhookSecret, methods));
        try {
            RestaurantPaymentCredential saved = credentials.saveAndFlush(credential);
            LOG.info("Stored payment credentials environment={} keyVersion={}",
                    environment, saved.getMasterKeyVersion());
            return new PaymentCredentialSummary(restaurantId, environment, saved.getEnabledMethods(),
                    saved.getWebhookEndpointId(), saved.getMasterKeyVersion(), saved.getUpdatedAt());
        } catch (DataIntegrityViolationException e) {
            throw new ProvisioningConflictException("The credentials were changed concurrently. Retry the request.");
        }
    }

    /**
     * The decrypted credentials a payment gateway uses to act for one restaurant, or empty when the restaurant has
     * none for the environment. The lookup is by restaurant and environment only, so one restaurant's key can never
     * be returned for another. The transaction covers the read only; callers use the key after it ends.
     *
     * <p>The enabled methods are the restaurant's own selection narrowed to what these credentials support, which
     * is the single point every provider call passes through, so no payment code can forget the narrowing.
     */
    @Transactional(readOnly = true)
    public Optional<PaymentGatewayCredential> findForCheckout(UUID restaurantId, PaymentEnvironment environment) {
        Objects.requireNonNull(restaurantId, "restaurantId");
        Objects.requireNonNull(environment, "environment");
        return credentials.findByRestaurantIdAndEnvironment(restaurantId, environment)
                .map(credential -> new PaymentGatewayCredential(restaurantId, environment,
                        credential.revealSecretKey(cipher),
                        effectiveMethods(restaurantId, environment, credential.getEnabledMethods())));
    }

    /**
     * What this restaurant's PayMongo setup supports for the environment, which is the ceiling its own settings may
     * pick from. Empty when no credentials are stored yet.
     */
    @Transactional(readOnly = true)
    public List<String> supportedMethods(UUID restaurantId, PaymentEnvironment environment) {
        Objects.requireNonNull(restaurantId, "restaurantId");
        Objects.requireNonNull(environment, "environment");
        return credentials.findByRestaurantIdAndEnvironment(restaurantId, environment)
                .map(RestaurantPaymentCredential::getEnabledMethods)
                .orElseGet(List::of);
    }

    /**
     * The restaurant's selection intersected with the stored credentials. An empty intersection falls back to the
     * credential set with a warning: that is a configuration mistake, and failing closed would break checkout for a
     * restaurant that is otherwise ready to take money.
     */
    private List<String> effectiveMethods(UUID restaurantId, PaymentEnvironment environment,
            List<String> supported) {
        List<String> selected = restaurants.findById(restaurantId)
                .flatMap(Restaurant::selectedPaymentMethods)
                .orElse(null);
        if (selected != null && !selected.isEmpty() && supported.stream().noneMatch(selected::contains)) {
            LOG.warn("Restaurant payment-method selection ignored environment={} selected={} supported={}",
                    environment, selected, supported);
        }
        return PaymentMethod.effective(supported, selected);
    }

    /**
     * The webhook signing secret of one restaurant and environment, or empty when none is stored. Like
     * {@link #findForCheckout}, the lookup is by restaurant and environment together, so the secret of one restaurant
     * (or of the other environment) is never returned for another. Used only to verify a signature.
     */
    @Transactional(readOnly = true)
    public Optional<WebhookSigningSecret> findWebhookSigningSecret(UUID restaurantId, PaymentEnvironment environment) {
        Objects.requireNonNull(restaurantId, "restaurantId");
        Objects.requireNonNull(environment, "environment");
        return credentials.findByRestaurantIdAndEnvironment(restaurantId, environment)
                .map(credential -> new WebhookSigningSecret(restaurantId, environment,
                        credential.revealWebhookSecret(cipher)));
    }

    private static void requireSecretKey(String secretKey, PaymentEnvironment environment) {
        String prefix = environment.secretKeyPrefix();
        if (secretKey == null || !secretKey.startsWith(prefix)
                || !SECRET_KEY_BODY.matcher(secretKey.substring(prefix.length())).matches()) {
            throw new IllegalArgumentException(
                    "Secret key must be a PayMongo %s secret key starting with %s".formatted(environment, prefix));
        }
    }

    private static void requireMatch(Pattern pattern, String value, String message) {
        if (value == null || !pattern.matcher(value).matches()) {
            throw new IllegalArgumentException(message);
        }
    }
}