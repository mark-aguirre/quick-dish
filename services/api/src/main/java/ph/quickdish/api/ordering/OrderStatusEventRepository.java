package ph.quickdish.api.ordering;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to an order's timeline; every query takes the restaurant id. */
interface OrderStatusEventRepository extends Repository<OrderStatusEvent, UUID> {

    OrderStatusEvent save(OrderStatusEvent event);

    OrderStatusEvent saveAndFlush(OrderStatusEvent event);

    List<OrderStatusEvent> findByRestaurantIdAndOrderIdOrderBySequenceAsc(UUID restaurantId, UUID orderId);

    /** The latest timeline entry of an order, to number the next one. */
    Optional<OrderStatusEvent> findFirstByRestaurantIdAndOrderIdOrderBySequenceDesc(UUID restaurantId, UUID orderId);
}
