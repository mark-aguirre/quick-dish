package ph.quickdish.api.tenant;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What may be shown after credentials are written: metadata only, never a secret or part of one. */
public record PaymentCredentialSummary(
        UUID restaurantId,
        PaymentEnvironment environment,
        List<String> enabledMethods,
        String webhookEndpointId,
        int keyVersion,
        Instant updatedAt) {
}