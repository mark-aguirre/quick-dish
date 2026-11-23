package ph.quickdish.api.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import ph.quickdish.api.common.crypto.AssociatedData;
import ph.quickdish.api.common.crypto.CredentialCipher;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One restaurant's PayMongo credentials for one environment. The secret key and the webhook
 * signing secret are held only as AES-GCM ciphertext; {@code toString} is not defined, so a log
 * statement can never print them.
 */
@Entity
@Table(name = "restaurant_payment_credentials")
public class RestaurantPaymentCredential implements TenantScoped {

    static final String SECRET_KEY_PURPOSE = "paymongo-secret-key";
    static final String WEBHOOK_SECRET_PURPOSE = "paymongo-webhook-secret";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 4)
    private PaymentEnvironment environment;

    @Column(name = "secret_key_ciphertext", nullable = false)
    private byte[] secretKeyCiphertext;

    @Column(name = "secret_key_nonce", nullable = false)
    private byte[] secretKeyNonce;

    @Column(name = "secret_key_master_key_version", nullable = false)
    private short secretKeyMasterKeyVersion;

    @Column(name = "webhook_endpoint_id", nullable = false, length = 64)
    private String webhookEndpointId;

    @Column(name = "webhook_secret_ciphertext", nullable = false)
    private byte[] webhookSecretCiphertext;

    @Column(name = "webhook_secret_nonce", nullable = false)
    private byte[] webhookSecretNonce;

    @Column(name = "webhook_secret_master_key_version", nullable = false)
    private short webhookSecretMasterKeyVersion;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "enabled_methods", nullable = false, columnDefinition = "text[]")
    private String[] enabledMethods;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected RestaurantPaymentCredential() {
    }

    private RestaurantPaymentCredential(UUID restaurantId, PaymentEnvironment environment) {
        this.restaurantId = restaurantId;
        this.environment = environment;
    }

    /** Creates the credential set for a restaurant and environment from already-encrypted secrets. */
    static RestaurantPaymentCredential create(UUID restaurantId, PaymentEnvironment environment,
            EncryptedValue secretKey, String webhookEndpointId, EncryptedValue webhookSecret,
            List<String> enabledMethods) {
        RestaurantPaymentCredential credential = new RestaurantPaymentCredential(
                Objects.requireNonNull(restaurantId, "restaurantId"),
                Objects.requireNonNull(environment, "environment"));
        credential.replace(secretKey, webhookEndpointId, webhookSecret, enabledMethods);
        return credential;
    }

    /** Replaces every credential field (rotation); the restaurant and environment never change. */
    void replace(EncryptedValue secretKey, String webhookEndpointId, EncryptedValue webhookSecret,
            List<String> enabledMethods) {
        this.secretKeyCiphertext = secretKey.ciphertext();
        this.secretKeyNonce = secretKey.nonce();
        this.secretKeyMasterKeyVersion = (short) secretKey.keyVersion();
        this.webhookEndpointId = Objects.requireNonNull(webhookEndpointId, "webhookEndpointId");
        this.webhookSecretCiphertext = webhookSecret.ciphertext();
        this.webhookSecretNonce = webhookSecret.nonce();
        this.webhookSecretMasterKeyVersion = (short) webhookSecret.keyVersion();
        this.enabledMethods = enabledMethods.toArray(String[]::new);
    }

    /** Associated data that binds the secret key ciphertext to this restaurant and environment. */
    static AssociatedData secretKeyContext(UUID restaurantId, PaymentEnvironment environment) {
        return AssociatedData.of(SECRET_KEY_PURPOSE, restaurantId, environment.name());
    }

    /** Associated data that binds the webhook secret ciphertext to this restaurant and environment. */
    static AssociatedData webhookSecretContext(UUID restaurantId, PaymentEnvironment environment) {
        return AssociatedData.of(WEBHOOK_SECRET_PURPOSE, restaurantId, environment.name());
    }

    /** Decrypts the PayMongo secret key. Callers must keep the result out of logs and responses. */
    String revealSecretKey(CredentialCipher cipher) {
        return cipher.decrypt(new EncryptedValue(secretKeyMasterKeyVersion, secretKeyNonce, secretKeyCiphertext),
                secretKeyContext(restaurantId, environment));
    }

    /** Decrypts the webhook signing secret. Callers must keep the result out of logs and responses. */
    String revealWebhookSecret(CredentialCipher cipher) {
        return cipher.decrypt(
                new EncryptedValue(webhookSecretMasterKeyVersion, webhookSecretNonce, webhookSecretCiphertext),
                webhookSecretContext(restaurantId, environment));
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

    public PaymentEnvironment getEnvironment() {
        return environment;
    }

    public String getWebhookEndpointId() {
        return webhookEndpointId;
    }

    public List<String> getEnabledMethods() {
        return List.of(enabledMethods);
    }

    /** Master key version of the secret key ciphertext. */
    public int getMasterKeyVersion() {
        return secretKeyMasterKeyVersion;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}