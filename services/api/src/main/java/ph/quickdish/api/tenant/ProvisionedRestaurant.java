package ph.quickdish.api.tenant;

import java.util.UUID;
import ph.quickdish.api.identity.StaffAccount;

/**
 * Result of provisioning. It contains no credential of any kind.
 *
 * @param replayed true when an earlier request with the same idempotency key already created the tenant
 */
public record ProvisionedRestaurant(
        UUID id, String slug, String name, boolean active, StaffAccount admin, boolean replayed) {

    ProvisionedRestaurant asReplay() {
        return new ProvisionedRestaurant(id, slug, name, active, admin, true);
    }
}