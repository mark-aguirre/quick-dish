package ph.quickdish.api.common.tenant;

/**
 * Marks a persistent entity that belongs to exactly one restaurant. Every JPA entity except
 * the restaurant itself must implement it; the architecture test enforces this.
 */
public interface TenantScoped {

    /** The owning restaurant. */
    TenantId tenantId();
}
