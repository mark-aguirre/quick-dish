package ph.quickdish.api.tenant;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * What a payment gateway needs to act for one restaurant: the decrypted PayMongo secret key and the methods the
 * restaurant has enabled. It is an in-process value and never a response body. It carries no webhook secret, and
 * {@link #toString()} hides the key so it cannot reach a log through string formatting.
 *
 * @param restaurantId the restaurant the credentials belong to
 * @param environment the PayMongo mode of this credential set
 * @param secretKey the PayMongo secret key in plaintext; keep it out of logs, exceptions and responses
 * @param enabledMethods the enabled payment method names (as used by PayMongo), in canonical order
 */
public record PaymentGatewayCredential(
        UUID restaurantId, PaymentEnvironment environment, String secretKey, List<String> enabledMethods) {

    public PaymentGatewayCredential {
        Objects.requireNonNull(restaurantId, "restaurantId");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(secretKey, "secretKey");
        enabledMethods = List.copyOf(enabledMethods);
    }

    @Override
    public String toString() {
        return "PaymentGatewayCredential[restaurantId=%s, environment=%s, secretKey=<redacted>, enabledMethods=%s]"
                .formatted(restaurantId, environment, enabledMethods);
    }
}
