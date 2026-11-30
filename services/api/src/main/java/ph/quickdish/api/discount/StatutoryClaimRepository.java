package ph.quickdish.api.discount;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped claim persistence; no unscoped id lookup is exposed. */
interface StatutoryClaimRepository extends Repository<StatutoryClaim, UUID> {

    StatutoryClaim saveAndFlush(StatutoryClaim claim);

    boolean existsByRestaurantIdAndOrderId(UUID restaurantId, UUID orderId);

    Optional<StatutoryClaim> findByRestaurantIdAndOrderId(UUID restaurantId, UUID orderId);
}
