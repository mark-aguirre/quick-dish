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
 *
 * <p>It releases against the order's <strong>whole</strong> amount due, never one tender's share of it. Since a
 * bill may be settled across several tenders, its callers record each one against
 * {@code payment.SettlementLedger} first and reach this only when the allocations have reached the amount due; a
 * part-paid order stays {@code AWAITING_PAYMENT} and no ticket is opened for it. The amount check below is what
 * makes that a rule rather than a convention: a caller that released on one partial tender would be answered
 * {@link Result#AMOUNT_MISMATCH} and change nothing.
 *
 * <p>Releasing is also where an order's work is opened: one {@link OrderTicketService} ticket per destination its
 * lines were routed to. An order whose every line needs no ticket has no work at all, so it is completed in this
 * same transaction and reaches no board; that is the one case the call leaves it {@code COMPLETED} rather than
 * {@code NEW}, which is why the result carries the status it was left in.
 */
@Service
public class OrderPaymentRelease {

    private static final Logger LOG = LoggerFactory.getLogger(OrderPaymentRelease.class);

    /**
     * What happened to the order, and the status it was left in.
     *
     * @param status the order's status after the call. For {@link Result#RELEASED} it is {@code NEW}, or
     *        {@code COMPLETED} when the order had no work for anyone to do; for every other result it is the
     *        status the order already had, and null when there is no such order
     */
    public record Released(Result result, OrderStatus status) {

        static Released of(Result result, OrderStatus status) {
            return new Released(result, status);
        }
    }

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
    private final OrderTicketService tickets;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    OrderPaymentRelease(OrderRepository orders, OrderStatusEventRepository timeline,
            OrderStockRestore stockRestore, OrderTicketService tickets, ApplicationEventPublisher events,
            Clock clock) {
        this.orders = orders;
        this.timeline = timeline;
        this.stockRestore = stockRestore;
        this.tickets = tickets;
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
    public Released release(TenantId tenant, UUID orderId, String orderNumber, long paidCentavos) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(orderNumber, "orderNumber");
        Order order = orders.lockByIdAndRestaurantId(orderId, tenant.value()).orElse(null);
        if (order == null) {
            return Released.of(Result.ORDER_NOT_FOUND, null);
        }
        if (!order.getOrderNumber().equals(orderNumber)) {
            return Released.of(Result.REFERENCE_MISMATCH, order.getStatus());
        }
        // What the payment was created from is the amount due: the payable plus the service charge on it, which is
        // what PayableOrderService charged. Comparing the payable alone could never match on a service-charged
        // restaurant, so no such order could be released at all, by cash or by a verified provider event. addExact
        // because both are bigint and a silent overflow here would release an order nobody paid for.
        if (Math.addExact(order.getTotalCentavos(), order.getServiceChargeCentavos()) != paidCentavos) {
            return Released.of(Result.AMOUNT_MISMATCH, order.getStatus());
        }
        if (order.getStatus() != OrderStatus.AWAITING_PAYMENT) {
            return Released.of(Result.NOT_AWAITING_PAYMENT, order.getStatus());
        }
        Instant now = clock.instant();
        int next = timeline.findFirstByRestaurantIdAndOrderIdOrderBySequenceDesc(tenant.value(), orderId)
                .map(last -> last.getSequence() + 1).orElse(1);
        order.releaseToKitchen(now);
        // One ticket per destination the order's lines belong to, opened here because an order still awaiting
        // payment has no work. The insert is idempotent against the unique index, so a retried webhook cannot
        // open a board twice.
        boolean noWork = tickets.openTickets(tenant, orderId, now) == 0;
        if (noWork) {
            // Every line needs no ticket, so the order is ready the moment it is released and no board ever shows
            // it. The customer sees Payment -> Sent to the kitchen -> Completed.
            order.completeWithoutPreparation(now);
        }
        // Flushed so the event can carry the version the order has once this transaction commits.
        orders.saveAndFlush(order);
        timeline.save(new OrderStatusEvent(tenant, orderId, next, OrderStatus.NEW, now));
        if (noWork) {
            timeline.save(new OrderStatusEvent(tenant, orderId, next + 1, OrderStatus.COMPLETED, now));
        }
        LOG.info("Order released to the kitchen orderNumber={} status={}", order.getOrderNumber(),
                order.getStatus());
        events.publishEvent(new OrderReleasedEvent(tenant, orderId, order.getPublicId(), order.getOrderNumber(),
                order.getTableLabel(), order.getVersion(), now));
        if (noWork) {
            // Both events, and in this order: the release happened and the status changed.
            events.publishEvent(new OrderStatusChangedEvent(tenant, orderId, order.getOrderNumber(),
                    order.getTableLabel(), OrderStatus.COMPLETED, order.getVersion(), now));
        }
        return Released.of(Result.RELEASED, order.getStatus());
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
