package ph.quickdish.api.payment;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Tenant-scoped access to payments; every query takes the restaurant id. No unscoped findById is inherited.
 *
 * <p>A subject may carry several tenders. {@code V42} narrowed {@code payments_restaurant_order_key} and
 * {@code payments_restaurant_share_key} to {@code status in ('CREATING', 'PENDING')}, so "one payment per subject"
 * became "one <em>live</em> payment per subject": PHP 500 in cash plus PHP 300 on a card is two {@code PAID} rows
 * against one order. Only the {@link #LIVE} lookups are therefore single-valued by index; everything {@code PAID}
 * is read as a list.
 *
 * <p>The two {@code ...ByRestaurantIdAnd<subject>} methods still answer with one payment, because that is what
 * their callers mean — the session to close, or the tender a refund reverses — and they answer with the live
 * session when there is one and the newest settled tender otherwise. On an undivided sale, which has exactly one
 * payment row, they return exactly what they returned before mixed tender existed.
 *
 * <p>An {@code EXPIRED} or {@code FAILED} row is the payment of nothing: a diner who tapped Pay, failed at the
 * provider and then walked to the counter leaves one behind, and no lookup here admits it.
 */
interface PaymentRepository extends Repository<Payment, UUID> {

    /** The live statuses, as a JPQL fragment: exactly the predicate the two partial unique indexes carry. */
    String LIVE = " and p.status in (ph.quickdish.api.payment.PaymentStatus.CREATING,"
            + " ph.quickdish.api.payment.PaymentStatus.PENDING)";

    /** The settled tenders of a subject, newest first, which is the order "the payment of this" reads them in. */
    String SETTLED = " and p.status = ph.quickdish.api.payment.PaymentStatus.PAID"
            + " order by p.createdAt desc, p.id desc";

    /** The order's live payment, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.orderId = :orderId" + LIVE)
    Optional<Payment> lockLiveByRestaurantIdAndOrderId(@Param("restaurantId") UUID restaurantId,
            @Param("orderId") UUID orderId);

    /** The order's live payment, read without a lock. */
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.orderId = :orderId" + LIVE)
    Optional<Payment> findLiveByRestaurantIdAndOrderId(@Param("restaurantId") UUID restaurantId,
            @Param("orderId") UUID orderId);

    /** The order's settled tenders, newest first, locked. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.orderId = :orderId" + SETTLED)
    List<Payment> lockSettledByRestaurantIdAndOrderId(@Param("restaurantId") UUID restaurantId,
            @Param("orderId") UUID orderId);

    /** The order's settled tenders, newest first. */
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.orderId = :orderId" + SETTLED)
    List<Payment> findSettledByRestaurantIdAndOrderId(@Param("restaurantId") UUID restaurantId,
            @Param("orderId") UUID orderId);

    /** Every tender against one order, oldest first: what an allocation list and a receipt's tender block read. */
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.orderId = :orderId"
            + " order by p.createdAt, p.id")
    List<Payment> findAllocationsByRestaurantIdAndOrderId(@Param("restaurantId") UUID restaurantId,
            @Param("orderId") UUID orderId);

    /**
     * The order's payment, locked: the live session when there is one, and the newest settled tender otherwise.
     * On an undivided sale there is only ever one row to answer with.
     */
    default Optional<Payment> lockByRestaurantIdAndOrderId(UUID restaurantId, UUID orderId) {
        Optional<Payment> live = lockLiveByRestaurantIdAndOrderId(restaurantId, orderId);
        return live.isPresent() ? live
                : lockSettledByRestaurantIdAndOrderId(restaurantId, orderId).stream().findFirst();
    }

    /** The same reading without a lock. */
    default Optional<Payment> findByRestaurantIdAndOrderId(UUID restaurantId, UUID orderId) {
        Optional<Payment> live = findLiveByRestaurantIdAndOrderId(restaurantId, orderId);
        return live.isPresent() ? live
                : findSettledByRestaurantIdAndOrderId(restaurantId, orderId).stream().findFirst();
    }

    /**
     * The share's live payment, locked. A share has payment rows of its own, which is what lets two diners pay two
     * shares of one bill at the same moment without contending: the existing claim and lease machinery keeps them
     * apart with no new code.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.tabShareId = :tabShareId" + LIVE)
    Optional<Payment> lockLiveByRestaurantIdAndTabShareId(@Param("restaurantId") UUID restaurantId,
            @Param("tabShareId") UUID tabShareId);

    /** The share's live payment, read without a lock. */
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.tabShareId = :tabShareId" + LIVE)
    Optional<Payment> findLiveByRestaurantIdAndTabShareId(@Param("restaurantId") UUID restaurantId,
            @Param("tabShareId") UUID tabShareId);

    /** The share's settled tenders, newest first, locked. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.tabShareId = :tabShareId" + SETTLED)
    List<Payment> lockSettledByRestaurantIdAndTabShareId(@Param("restaurantId") UUID restaurantId,
            @Param("tabShareId") UUID tabShareId);

    /** The share's settled tenders, newest first. */
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.tabShareId = :tabShareId" + SETTLED)
    List<Payment> findSettledByRestaurantIdAndTabShareId(@Param("restaurantId") UUID restaurantId,
            @Param("tabShareId") UUID tabShareId);

    /** Every tender against one share, oldest first. */
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.tabShareId = :tabShareId"
            + " order by p.createdAt, p.id")
    List<Payment> findAllocationsByRestaurantIdAndTabShareId(@Param("restaurantId") UUID restaurantId,
            @Param("tabShareId") UUID tabShareId);

    /** The share's payment, locked: the live session when there is one, the newest settled tender otherwise. */
    default Optional<Payment> lockByRestaurantIdAndTabShareId(UUID restaurantId, UUID tabShareId) {
        Optional<Payment> live = lockLiveByRestaurantIdAndTabShareId(restaurantId, tabShareId);
        return live.isPresent() ? live
                : lockSettledByRestaurantIdAndTabShareId(restaurantId, tabShareId).stream().findFirst();
    }

    /** The same reading without a lock. */
    default Optional<Payment> findByRestaurantIdAndTabShareId(UUID restaurantId, UUID tabShareId) {
        Optional<Payment> live = findLiveByRestaurantIdAndTabShareId(restaurantId, tabShareId);
        return live.isPresent() ? live
                : findSettledByRestaurantIdAndTabShareId(restaurantId, tabShareId).stream().findFirst();
    }

    /** One payment by its id, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.restaurantId = :restaurantId and p.id = :id")
    Optional<Payment> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId, @Param("id") UUID id);
}
