package ph.quickdish.api.payment;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Tenant-scoped access to payments; every query takes the restaurant id. No unscoped findById is inherited.
 *
 * <p>Every lookup by subject is narrowed to the <em>settleable</em> statuses, which is the same predicate as the
 * partial unique indexes behind them: at most one {@code CREATING}, {@code PENDING} or {@code PAID} payment per
 * order and per share. A diner who tapped Pay, failed at the provider and then walked to the counter leaves an
 * {@code EXPIRED} row behind, so "the payment of this order" is only a single row once those are excluded — and an
 * expired attempt is not the payment of anything.
 */
interface PaymentRepository extends Repository<Payment, UUID> {

    /** The settleable statuses, as a JPQL fragment: the same set the partial unique indexes are built over. */
    String SETTLEABLE = " and p.status in (ph.quickdish.api.payment.PaymentStatus.CREATING,"
            + " ph.quickdish.api.payment.PaymentStatus.PENDING, ph.quickdish.api.payment.PaymentStatus.PAID)";

    /** The order's settleable payment, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.orderId = :orderId" + SETTLEABLE)
    Optional<Payment> lockByRestaurantIdAndOrderId(@Param("restaurantId") UUID restaurantId,
            @Param("orderId") UUID orderId);

    /** The order's settleable payment, read without a lock. */
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.orderId = :orderId" + SETTLEABLE)
    Optional<Payment> findByRestaurantIdAndOrderId(@Param("restaurantId") UUID restaurantId,
            @Param("orderId") UUID orderId);

    /**
     * The share's settleable payment, locked. A share has a payment row of its own, which is what lets two diners
     * pay two shares of one bill at the same moment without contending: the existing claim and lease machinery
     * keeps them apart with no new code.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.tabShareId = :tabShareId"
            + SETTLEABLE)
    Optional<Payment> lockByRestaurantIdAndTabShareId(@Param("restaurantId") UUID restaurantId,
            @Param("tabShareId") UUID tabShareId);

    /** The share's settleable payment, read without a lock. */
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.tabShareId = :tabShareId"
            + SETTLEABLE)
    Optional<Payment> findByRestaurantIdAndTabShareId(@Param("restaurantId") UUID restaurantId,
            @Param("tabShareId") UUID tabShareId);

    /** One payment by its id, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.id = :id")
    Optional<Payment> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId, @Param("id") UUID id);
}
