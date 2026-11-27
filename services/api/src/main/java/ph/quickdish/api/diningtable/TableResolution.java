package ph.quickdish.api.diningtable;

import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/** Restaurant, table, and chair identity resolved exclusively from one opaque scene token. */
public record TableResolution(
        TenantId tenantId,
        UUID tableId,
        String tableLabel,
        UUID chairId,
        String chairLabel,
        boolean orderingEnabled,
        String restaurantName,
        String restaurantSlug) {

    /** Compatibility constructor for tests that only price catalog items and do not start checkout. */
    public TableResolution(TenantId tenantId, UUID tableId, String tableLabel, String restaurantName,
            String restaurantSlug) {
        this(tenantId, tableId, tableLabel, null, null, false, restaurantName, restaurantSlug);
    }
}
