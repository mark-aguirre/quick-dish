package ph.quickdish.api.tenant;

/**
 * Everything needed to provision a restaurant and its first administrator.
 *
 * @param idempotencyKey operator-chosen key; the same key with the same request yields the same tenant
 * @param adminPassword  plaintext, hashed before storage; excluded from {@link #toString()}
 */
public record ProvisionRestaurantCommand(
        String idempotencyKey,
        String slug,
        String name,
        String adminEmail,
        String adminDisplayName,
        String adminPassword) {

    @Override
    public String toString() {
        return "ProvisionRestaurantCommand[idempotencyKey=%s, slug=%s, adminEmail=%s, adminPassword=<redacted>]"
                .formatted(idempotencyKey, slug, adminEmail);
    }
}