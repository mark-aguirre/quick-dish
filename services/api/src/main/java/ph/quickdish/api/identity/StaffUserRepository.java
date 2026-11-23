package ph.quickdish.api.identity;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;
import ph.quickdish.api.common.tenant.TenantContext;

/**
 * Tenant-scoped access to staff users. It extends the marker {@link Repository} so no unscoped
 * findById/findAll/deleteById is inherited. Every query takes the restaurant id explicitly, and
 * the {@code ...InCurrentTenant} defaults take it from {@link TenantContext}, failing when absent.
 */
public interface StaffUserRepository extends Repository<StaffUser, UUID> {

    StaffUser save(StaffUser user);

    Optional<StaffUser> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    /** The email must already be normalized with {@link StaffUser#normalizeEmail(String)}. */
    Optional<StaffUser> findByRestaurantIdAndEmail(UUID restaurantId, String normalizedEmail);

    default Optional<StaffUser> findByIdInCurrentTenant(UUID id) {
        return findByIdAndRestaurantId(id, TenantContext.requireTenantId().value());
    }
}
