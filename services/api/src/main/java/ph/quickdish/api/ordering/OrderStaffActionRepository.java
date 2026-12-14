package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to the order action trail; every query takes the restaurant id. There is no update or
 * delete method, because the table is insert-only.
 */
interface OrderStaffActionRepository extends Repository<OrderStaffAction, UUID> {

    OrderStaffAction saveAndFlush(OrderStaffAction action);

    /** The act this restaurant already recorded for a caller key, if any. The replay of a cancel reads it. */
    Optional<OrderStaffAction> findByRestaurantIdAndClientRequestId(UUID restaurantId, UUID clientRequestId);

    /** The newest act on one order, which the staff order payload shows as {@code lastAction}. */
    Optional<OrderStaffAction> findFirstByRestaurantIdAndOrderIdOrderByCreatedAtDescIdDesc(UUID restaurantId,
            UUID orderId);

    /** How many acts this order has, all time: the per-order cap counts rows, not memory. */
    long countByRestaurantIdAndOrderId(UUID restaurantId, UUID orderId);

    /** How many acts this restaurant has since {@code since}: the per-restaurant hourly cap. */
    long countByRestaurantIdAndCreatedAtGreaterThanEqual(UUID restaurantId, Instant since);
}
