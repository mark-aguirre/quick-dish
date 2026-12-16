package ph.quickdish.api.payment;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped access to payments; every query takes the restaurant id. No unscoped findById is inherited. */
interface PaymentRepository extends Repository<Payment, UUID> {

    /** The order's payment, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.orderId = :orderId")
    Optional<Payment> lockByRestaurantIdAndOrderId(@Param("restaurantId") UUID restaurantId,
            @Param("orderId") UUID orderId);

    /** The order's payment, read without a lock. */
    Optional<Payment> findByRestaurantIdAndOrderId(UUID restaurantId, UUID orderId);

    /**
     * The share's payment, locked. A share has a payment row of its own, which is what lets two diners pay two
     * shares of one bill at the same moment without contending: the existing claim and lease machinery keeps them
     * apart with no new code.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.tabShareId = :tabShareId")
    Optional<Payment> lockByRestaurantIdAndTabShareId(@Param("restaurantId") UUID restaurantId,
            @Param("tabShareId") UUID tabShareId);

    /** The share's payment, read without a lock. */
    Optional<Payment> findByRestaurantIdAndTabShareId(UUID restaurantId, UUID tabShareId);

    /** One payment by its id, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.id = :id")
    Optional<Payment> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId, @Param("id") UUID id);
}
