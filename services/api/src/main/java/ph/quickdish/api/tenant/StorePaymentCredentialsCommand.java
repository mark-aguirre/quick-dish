package ph.quickdish.api.tenant;

import java.util.List;
import java.util.UUID;

/**
 * Credentials to store for one restaurant and environment. {@link #toString()} excludes both secrets.
 *
 * @param environment exactly {@code TEST} or {@code LIVE}
 */
public record StorePaymentCredentialsCommand(
        UUID restaurantId,
        String environment,
        String secretKey,
        String webhookEndpointId,
        String webhookSecret,
        List<String> enabledMethods) {

    @Override
    public String toString() {
        return "StorePaymentCredentialsCommand[restaurantId=%s, environment=%s, secrets=<redacted>]"
                .formatted(restaurantId, environment);
    }
}