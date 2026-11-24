package ph.quickdish.api.diningtable;

import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * What a valid scene token resolves to: the tenant and table it opens, and the names shown to the customer. The
 * tenant comes from the stored table row, never from the request, so later public use cases can run for it safely.
 */
public record TableResolution(
        TenantId tenantId, UUID tableId, String tableLabel, String restaurantName, String restaurantSlug) {
}
