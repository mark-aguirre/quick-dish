package ph.quickdish.api.common.tenant;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Holds the tenant for the current unit of work. There is deliberately no way to read the
 * tenant as "optional" and no default: code that needs a tenant calls {@link #requireTenantId()}
 * and fails when none is bound, so a missing binding can never widen a query to all tenants.
 *
 * <p>The binding is per thread and is not inherited by threads started inside the supplier.
 * Work handed to another thread must re-bind the tenant with {@link #runAs}. Only trusted
 * code (the JWT filter, scene-token resolution, tests) may bind a tenant.
 */
public final class TenantContext {

    private static final ThreadLocal<TenantId> CURRENT = new ThreadLocal<>();

    private TenantContext() {
    }

    /**
     * Returns the bound tenant.
     *
     * @throws MissingTenantException when no tenant is bound
     */
    public static TenantId requireTenantId() {
        TenantId tenantId = CURRENT.get();
        if (tenantId == null) {
            throw new MissingTenantException();
        }
        return tenantId;
    }

    /**
     * Runs the supplier with the tenant bound, then restores the previous binding
     * (or clears it) even when the supplier throws.
     */
    public static <T> T runAs(TenantId tenantId, Supplier<T> work) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(work, "work");
        TenantId previous = CURRENT.get();
        CURRENT.set(tenantId);
        try {
            return work.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /**
     * Raised when tenant-scoped work runs without a bound tenant. This is a programming error.
     * It deliberately is not an IllegalStateException, which Spring Data would translate into a
     * data-access exception when thrown from a repository default method.
     */
    public static final class MissingTenantException extends RuntimeException {

        public MissingTenantException() {
            super("No tenant is bound to the current unit of work");
        }
    }
}
