package ph.quickdish.api.ordering;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.promotion.PromotionReservationService;

/**
 * Releases an order a merchant promotion left nothing to pay for. There is no payment provider in this path at all:
 * no payment row is created, nothing is charged, and the order reaches the kitchen only because its own frozen
 * calculation says the customer owes zero.
 *
 * <p>Three things are required before anything moves: the order's calculation must be frozen (so the amount can no
 * longer change), that frozen calculation must be payable zero, and a merchant promotion must be the reason it is
 * zero. An order that costs nothing without a promotion is not released here. The transition itself goes through
 * {@link OrderPaymentRelease}, so a zero-pay order gets the same single audited {@code NEW} timeline entry and the
 * same released event as a paid one. Repeating the request on an already released order changes nothing and is not
 * an error, which is what makes a lost response safe to retry.
 */
@Service
public class ZeroPayOrderRelease {

    private static final Logger LOG = LoggerFactory.getLogger(ZeroPayOrderRelease.class);

    private final JdbcClient jdbc;
    private final OrderPaymentRelease release;
    private final PromotionReservationService reservations;
    private final Clock clock;

    ZeroPayOrderRelease(JdbcClient jdbc, OrderPaymentRelease release, PromotionReservationService reservations,
            Clock clock) {
        this.jdbc = jdbc;
        this.release = release;
        this.reservations = reservations;
        this.clock = clock;
    }

    /**
     * @throws ApiProblemException {@code 409} when the order still has an amount to pay, its calculation is not
     *         frozen, or it is no longer waiting for payment
     */
    @Transactional
    public void confirm(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        ZeroPayOrder order = read(tenant, orderId);
        if (order.frozenSnapshotId() == null || order.payableCentavos() == null || order.payableCentavos() != 0
                || order.merchantDiscountCentavos() <= 0) {
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "This order's final amount is not zero. Pay it to send it to the kitchen.");
        }
        if (order.status() != OrderStatus.AWAITING_PAYMENT) {
            if (order.status() == OrderStatus.PAYMENT_FAILED) {
                throw new ApiProblemException(HttpStatus.CONFLICT,
                        "This order is no longer waiting for payment. Check the order status.");
            }
            return;
        }
        OrderPaymentRelease.Result result = release.release(tenant, orderId, order.orderNumber(), 0).result();
        if (result != OrderPaymentRelease.Result.RELEASED) {
            throw new IllegalStateException("A frozen zero-pay order could not be released: " + result);
        }
        // The order is in the kitchen's hands, so the capacity its promotions were holding is really used. It is
        // redeemed in this same transaction, which is also what makes a repeat of this request harmless.
        reservations.redeem(tenant, orderId, clock.instant());
        LOG.info("Zero-pay order confirmed without a payment orderNumber={}", order.orderNumber());
    }

    private ZeroPayOrder read(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select o.order_number, o.status, o.frozen_calculation_snapshot_id,
                       cs.merchant_discount_centavos, cs.payable_centavos
                  from orders o
                  left join calculation_snapshots cs
                    on cs.restaurant_id = o.restaurant_id and cs.id = o.frozen_calculation_snapshot_id
                 where o.restaurant_id = :tenant and o.id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((row, number) -> {
                    String orderNumber = row.getString("order_number");
                    OrderStatus status = OrderStatus.valueOf(row.getString("status"));
                    UUID frozen = row.getObject("frozen_calculation_snapshot_id", UUID.class);
                    long merchantDiscount = row.getLong("merchant_discount_centavos");
                    long payable = row.getLong("payable_centavos");
                    return new ZeroPayOrder(orderNumber, status, frozen, merchantDiscount,
                            row.wasNull() ? null : payable);
                })
                .optional()
                .orElseThrow(() -> new IllegalStateException("The zero-pay order is missing"));
    }

    private record ZeroPayOrder(String orderNumber, OrderStatus status, UUID frozenSnapshotId,
            long merchantDiscountCentavos, Long payableCentavos) {
    }
}
