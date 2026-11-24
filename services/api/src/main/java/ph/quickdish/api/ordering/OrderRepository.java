package ph.quickdish.api.ordering;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to orders; every query takes the restaurant id. No unscoped findById is inherited. */
interface OrderRepository extends Repository<Order, UUID> {

    Order saveAndFlush(Order order);

    Optional<Order> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    /** The order a restaurant already created for a client request key, if any. */
    Optional<Order> findByRestaurantIdAndClientRequestId(UUID restaurantId, String clientRequestId);
}
