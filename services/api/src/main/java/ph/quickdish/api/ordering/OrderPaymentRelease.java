package ph.quickdish.api.ordering;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The one place an order leaves {@code AWAITING_PAYMENT}: the payment step calls it after a verified provider webhook
 * confirmed the payment. It must run inside the caller's transaction (the payment becomes PAID in the same transaction,
 * so the two can never disagree), which {@link Propagation#MANDATORY} enforces.
 *
 * <p>The order is looked up by restaurant and id together, locked, and compared with what the provider says was paid
 * (its total and its number) before anything changes. Only an order still {@code AWAITING_PAYMENT} moves, to
 * {@code NEW}; the timeline gets its next entry and one {@link OrderReleasedEvent} is published. Any other state, or a
 * mismatch, changes nothing and is reported, so a repeat can never release an order twice.
 */
@Service
public class OrderPaymentRelease {

    private static final Logger LOG = LoggerFactory.getLogger(OrderPaymentRelease.class);

    /** What happened to the order. Only {@link #RELEASED} changed anything. */
    public enum Result {
        /** The order moved from AWAITING_PAYMENT to NEW. */
        RELEASED,
        /** This restaurant has no such order. */
        ORDER_NOT_FOUND,
        /** The provider's reference is not this order's number. */
        REFERENCE_MISMATCH,
        /** The amount paid is not this order's amount due (its payable plus the service charge on it). */
        AMOUNT_MISMATCH,
        /** The order is not waiting for payment (already released, failed or further along). */
        NOT_AWAITING_PAYMENT
    }

    private final OrderRepository orders;
    private final OrderStatusEventRepository timeline;
    private final OrderStockRestore stockRestore;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    OrderPaymentRelease(OrderRepository orders, OrderStatusEventRepository timeline,
            OrderStockRestore stockRestore, ApplicationEventPublisher events, Clock clock) {
        this.orders = orders;
        this.timeline = timeline;
        this.stockRestore = stockRestore;
        this.events = events;
        this.clock = clock;
    }

    /**
     * @param tenant the restaurant that owns the payment
     * @param orderId the order the payment belongs to
     * @param orderNumber the reference the provider reported; must equal the order's number
     * @param paidCentavos the amount that was paid; must equal the order's amount due, which is its payable plus
     *        the service charge on it
     * @throws org.springframework.transaction.IllegalTransactionStateException when no transaction is active
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Result release(TenantId tenant, UUID orderId, String orderNumber, long paidCentavos) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(orderNumber, "orderNumber");
        Order order = orders.lockByIdAndRestaurantId(orderId, tenant.value()).orElse(null);
        if (order == null) {
            return Result.ORDER_NOT_FOUND;
        }
        if (!order.getOrderNumber().equals(orderNumber)) {
            return Result.REFERENCE_MISMATCH;
        }
        // What the payment was created from is the amount due: the payable plus the service charge on it, which is
        // what PayableOrderService charged. Comparing the payable alone could never match on a service-charged
        // restaurant, so no such order could be released at all, by cash or by a verified provider event. addExact
        // because both are bigint and a silent overflow here would release an order nobody paid for.
        if (Math.addExact(order.getTotalCentavos(), order.getServiceChargeCentavos()) != paidCentavos) {
            return Result.AMOUNT_MISMATCH;
        }
        if (order.getStatus() != OrderStatus.AWAITING_PAYMENT) {
            return Result.NOT_AWAITING_PAYMENT;
        }
        Instant now = clock.instant();
        int next = timeline.findFirstByRestaurantIdAndOrderIdOrderBySequenceDesc(tenant.value(), orderId)
                .map(last -> last.getSequence() + 1).orElse(1);
        order.releaseToKitchen(now);
        // Flushed so the event can carry the version the order has once this transaction commits.
        orders.saveAndFlush(order);
        timeline.save(new OrderStatusEvent(tenant, orderId, next, OrderStatus.NEW, now));
        LOG.info("Order released to the kitchen orderNumber={}", order.getOrderNumber());
        events.publishEvent(new OrderReleasedEvent(tenant, orderId, order.getPublicId(), order.getOrderNumber(),
                order.getTableLabel(), order.getVersion(), now));
        return Result.RELEASED;
    }

    /**
     * The other way out of {@code AWAITING_PAYMENT}: the order's checkout was closed unpaid, so it becomes
     * {@code PAYMENT_FAILED} and gets its next timeline entry. Nothing is published, because the order never
     * reached the kitchen. An order in any other state is left exactly as it is, so this is safe to repeat. The
     * units it was holding go back to the stock of the products that track it, which is the release half of the
     * hold a checkout takes.
     *
     * @return true when this call failed the order
     * @throws org.springframework.transaction.IllegalTransactionStateException when no transaction is active
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean failPayment(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Order order = orders.lockByIdAndRestaurantId(orderId, tenant.value()).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.AWAITING_PAYMENT) {
            return false;
        }
        // Before the status moves, so the status gate above is what makes this run exactly once per order.
        stockRestore.restoreRemaining(tenant, orderId);
        Instant now = clock.instant();
        int next = timeline.findFirstByRestaurantIdAndOrderIdOrderBySequenceDesc(tenant.value(), orderId)
                .map(last -> last.getSequence() + 1).orElse(1);
        order.failPayment(now);
        orders.saveAndFlush(order);
        timeline.save(new OrderStatusEvent(tenant, orderId, next, OrderStatus.PAYMENT_FAILED, now));
        LOG.info("Order closed unpaid orderNumber={}", order.getOrderNumber());
        return true;
    }
}
