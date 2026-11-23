package ph.quickdish.api.common.tenant;

import java.util.Objects;
import java.util.UUID;

/**
 * Identifier of a restaurant, the tenant key carried by every tenant-owned row.
 * Obtain one from a verified source (staff JWT or resolved scene token), never from request data.
 */
public record TenantId(UUID value) {

    public TenantId {
        Objects.requireNonNull(value, "value");
    }
}
