package ph.quickdish.api.tenant;

import java.util.Objects;
import java.util.UUID;

/**
 * The decrypted secret that signs one restaurant's PayMongo webhooks for one environment. It exists only to verify a
 * signature: an in-process value, never a response body, and {@link #toString()} hides the secret so it cannot reach a
 * log through string formatting.
 *
 * @param restaurantId the restaurant the secret belongs to
 * @param environment the PayMongo mode of the webhook endpoint the secret belongs to
 * @param secret the signing secret in plaintext; keep it out of logs, exceptions and responses
 */
public record WebhookSigningSecret(UUID restaurantId, PaymentEnvironment environment, String secret) {

    public WebhookSigningSecret {
        Objects.requireNonNull(restaurantId, "restaurantId");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(secret, "secret");
    }

    @Override
    public String toString() {
        return "WebhookSigningSecret[restaurantId=%s, environment=%s, secret=<redacted>]"
                .formatted(restaurantId, environment);
    }
}
