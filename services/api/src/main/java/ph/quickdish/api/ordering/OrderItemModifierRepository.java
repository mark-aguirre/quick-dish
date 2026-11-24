package ph.quickdish.api.ordering;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to the options chosen on order lines; every query takes the restaurant id. */
interface OrderItemModifierRepository extends Repository<OrderItemModifier, UUID> {

    OrderItemModifier save(OrderItemModifier modifier);

    List<OrderItemModifier> findByRestaurantIdAndOrderIdOrderByPositionAsc(UUID restaurantId, UUID orderId);
}
