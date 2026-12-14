package ph.quickdish.api.payment;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped access to refunds; every query takes the restaurant id. No unscoped findById is inherited. */
interface RefundRepository extends Repository<Refund, UUID> {

    Refund saveAndFlush(Refund refund);

    Optional<Refund> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    /** The refund a restaurant already created for a caller key, if any. */
    Optional<Refund> findByRestaurantIdAndClientRequestId(UUID restaurantId, UUID clientRequestId);

    /**
     * One refund, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. It is the first resource
     * of the one global lock order, so a holder of this lock may still take the payment's but never the order's.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Refund r where r.restaurantId = :restaurantId and r.id = :id")
    Optional<Refund> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId, @Param("id") UUID id);

    /**
     * The refund the provider's own id names, locked. A refund webhook knows that id and not ours, and a refund it
     * does not match is a refund this product never created.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Refund r where r.restaurantId = :restaurantId and r.providerRefundId = :providerRefundId")
    Optional<Refund> lockByRestaurantIdAndProviderRefundId(@Param("restaurantId") UUID restaurantId,
            @Param("providerRefundId") String providerRefundId);
}
