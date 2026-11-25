package ph.quickdish.api.ordering;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped access to orders; every query takes the restaurant id. No unscoped findById is inherited. */
interface OrderRepository extends Repository<Order, UUID> {

    Order saveAndFlush(Order order);

    Optional<Order> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    /** The order a restaurant already created for a client request key, if any. */
    Optional<Order> findByRestaurantIdAndClientRequestId(UUID restaurantId, UUID clientRequestId);

    /** The order, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id and o.restaurantId = :restaurantId")
    Optional<Order> lockByIdAndRestaurantId(@Param("id") UUID id, @Param("restaurantId") UUID restaurantId);
}
