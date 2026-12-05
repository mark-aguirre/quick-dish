package ph.quickdish.api.discount;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to the insert-only discount selections. */
interface OrderDiscountSelectionRepository extends Repository<OrderDiscountSelection, UUID> {

    OrderDiscountSelection saveAndFlush(OrderDiscountSelection selection);

    Optional<OrderDiscountSelection> findByRestaurantIdAndSnapshotId(UUID restaurantId, UUID snapshotId);

    Optional<OrderDiscountSelection> findFirstByRestaurantIdAndOrderIdOrderByCreatedAtDesc(
            UUID restaurantId, UUID orderId);
}
