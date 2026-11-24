package ph.quickdish.api.ordering;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to order lines; every query takes the restaurant id. */
interface OrderItemRepository extends Repository<OrderItem, UUID> {

    OrderItem save(OrderItem item);

    List<OrderItem> findByRestaurantIdAndOrderIdOrderByPositionAsc(UUID restaurantId, UUID orderId);
}
