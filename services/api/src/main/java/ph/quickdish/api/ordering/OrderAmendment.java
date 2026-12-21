package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Everything the money side does to an order: cancel it, take units off its ticket, read its locked state, and
 * append to its trail of staff acts. The money side owns the refunds; this owns the order row, its timeline, the
 * action trail and the two domain events, so neither feature ever names the other's tables.
 *
 * <p>Every method must run inside the caller's transaction, which {@link Propagation#MANDATORY} enforces: a refund
 * and the cancel it pays for are one decision, and a trail row written in its own transaction could outlive a
 * refund that rolled back. The order row is locked here, never before the payment row, which is the one global
 * lock order this product keeps: refund row, then payment, then order.
 */
@Service
public class OrderAmendment {

    private static final Logger LOG = LoggerFactory.getLogger(OrderAmendment.class);

    /** The order's status and version as read under its row lock, with the number a log line may carry. */
    public record LockedOrder(OrderStatus status, long version, String orderNumber) {
    }

    /**
     * One act to append to the trail.
     *
     * @param note the staff member's own explanation, or null; it never reaches a diner or a provider
     * @param refundId the refund this act created, or null when it created none
     * @param clientRequestId the caller's own key, or null for a pass with no caller behind it
     * @param amountCentavos what the act moved back, in integer centavos, or 0 when it moved nothing
     * @param overrideGrantId the manager's grant that authorised it, or null when the actor held the permission
     *        outright
     */
    public record StaffActionRecord(OrderAction action, OrderActionReason reason, String note, UUID actorId,
            UUID refundId, UUID clientRequestId, Instant at, long amountCentavos, UUID overrideGrantId) {

        /** An act with no money behind it and no manager approval, which is every pass this product makes itself. */
        public StaffActionRecord(OrderAction action, OrderActionReason reason, String note, UUID actorId,
                UUID refundId, UUID clientRequestId, Instant at) {
            this(action, reason, note, actorId, refundId, clientRequestId, at, 0, null);
        }
    }

    /** How many money actions the window holds, for the two caps. */
    public record ActionCounts(long forThisOrder, long forThisRestaurantInWindow) {
    }

    /** The act a caller key already wrote, so a repeat of it is a replay rather than a second act. */
    public record StaffActionRef(UUID id, UUID orderId, OrderAction action, UUID refundId) {
    }

    /** Whole units of one order line that a refund has taken off the ticket. */
    public record VoidedUnits(UUID orderItemId, int quantity) {

        public VoidedUnits {
            Objects.requireNonNull(orderItemId, "orderItemId");
        }
    }

    private final OrderRepository orders;
    private final OrderStatusEventRepository timeline;
    private final OrderStaffActionRepository actions;
    private final OrderStockRestore stockRestore;
    private final OrderTicketService tickets;
    private final ApplicationEventPublisher events;
    private final AuditTrail audit;

    OrderAmendment(OrderRepository orders, OrderStatusEventRepository timeline, OrderStaffActionRepository actions,
            OrderStockRestore stockRestore, OrderTicketService tickets, ApplicationEventPublisher events,
            AuditTrail audit) {
        this.orders = orders;
        this.timeline = timeline;
        this.actions = actions;
        this.stockRestore = stockRestore;
        this.tickets = tickets;
        this.events = events;
        this.audit = audit;
    }

    /**
     * Moves a cancellable order to {@code CANCELLED}, cancels every board's unfinished work on it, writes its next
     * timeline entry, raises its version and publishes {@link OrderStatusChangedEvent} for delivery after commit.
     * Every unit still on its ticket goes back to the stock of the products that track it, because nobody will
     * make this food now.
     *
     * @param expectedVersion the version the caller proved under this transaction's lock
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such order,
     *         {@code 409 order-changed} when the version moved, {@code 409 order-not-cancellable} when the status
     *         did
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancel(TenantId tenant, UUID orderId, long expectedVersion, Instant at) {
        Order order = locked(tenant, orderId);
        requireVersion(order, expectedVersion);
        if (!order.getStatus().isCancellable()) {
            throw OrderRules.orderNotCancellable();
        }
        // Before the status moves, so the status gate above is what makes this run exactly once per order.
        stockRestore.restoreRemaining(tenant, orderId);
        // Every board's unfinished work on this order goes with it. A cancelled ticket is left out of the
        // derivation, so no later read can resolve the order back to PREPARING.
        tickets.cancelTickets(tenant, orderId, at);
        order.cancel(at);
        // Flushed so the event can carry the version the order has once this transaction commits.
        orders.saveAndFlush(order);
        timeline.save(new OrderStatusEvent(tenant, orderId, nextSequence(tenant, orderId), OrderStatus.CANCELLED,
                at));
        LOG.info("Order cancelled orderNumber={}", order.getOrderNumber());
        events.publishEvent(new OrderStatusChangedEvent(tenant, orderId, order.getOrderNumber(),
                order.getTableLabel(), OrderStatus.CANCELLED, order.getVersion(), at));
    }

    /**
     * Records that units left the order's ticket: the version moves, the timeline gets its next entry and
     * {@link OrderAmendedEvent} is published for delivery after commit. It writes no quantities of its own, which
     * is deliberate: the voided units live on the refund's own lines, so they have exactly one source. Those units
     * do go back to the stock of the products that track it, because the kitchen will not make them.
     *
     * @param voided the units this refund took off, used only to decide whose stock goes back
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such order,
     *         {@code 409 order-changed} when the version moved
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void voidLines(TenantId tenant, UUID orderId, long expectedVersion, List<VoidedUnits> voided,
            Instant at) {
        Order order = locked(tenant, orderId);
        requireVersion(order, expectedVersion);
        stockRestore.restoreVoidedUnits(tenant, orderId, voided);
        order.amend(at);
        orders.saveAndFlush(order);
        timeline.save(new OrderStatusEvent(tenant, orderId, nextSequence(tenant, orderId), order.getStatus(), at));
        LOG.info("Order amended orderNumber={}", order.getOrderNumber());
        events.publishEvent(new OrderAmendedEvent(tenant, orderId, order.getOrderNumber(), order.getTableLabel(),
                order.getVersion(), at));
    }

    /**
     * Moves every live round of one tab to another table and republishes each round's kitchen event.
     *
     * <p>{@code orders.table_id} and {@code table_label} are snapshots taken at placement, so without this the
     * kitchen board and the printed ticket would keep saying "Table 4" while the tab, the staff screen and the
     * diner's phone say "Table 9" — and the cook would deliver the food to the wrong table, which is the only
     * consequence of a move a diner actually feels. Only the order header moves: {@code order_items} and their
     * modifiers are immutable by trigger and are never touched.
     *
     * @return how many rounds moved
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int moveTabRounds(TenantId tenant, UUID tabId, UUID tableId, String tableLabel, Instant at) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tabId, "tabId");
        Objects.requireNonNull(tableId, "tableId");
        Objects.requireNonNull(tableLabel, "tableLabel");
        List<Order> rounds = orders.findByRestaurantIdAndTabIdOrderByTabRoundSequenceAsc(tenant.value(), tabId);
        int moved = 0;
        for (Order round : rounds) {
            if (!round.getStatus().isOnKitchenBoard()) {
                continue;
            }
            round.moveToTable(tableId, tableLabel, at);
            orders.saveAndFlush(round);
            events.publishEvent(new OrderAmendedEvent(tenant, round.getId(), round.getOrderNumber(), tableLabel,
                    round.getVersion(), at));
            moved++;
        }
        LOG.info("Tab rounds moved to another table rounds={}", moved);
        return moved;
    }

    /**
     * The order's status and version under its row lock, for the gates that decide what may be done to it.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such order
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedOrder lockedState(TenantId tenant, UUID orderId) {
        Order order = locked(tenant, orderId);
        return new LockedOrder(order.getStatus(), order.getVersion(), order.getOrderNumber());
    }

    /**
     * Appends one act to this order's trail and returns its id, and records the same act in the restaurant's audit
     * trail beside it.
     *
     * <p>Two rows, on purpose. {@code order_staff_actions} stays the system of record for the money: it carries
     * the constraints only this domain's acts make sense under, and the refund it created. The audit row names the
     * act, the actor, the roles they held and the manager who approved it, and points at the trail row rather than
     * restating it — which is what lets one screen answer "who did what" across menu edits, settings changes and
     * refunds at once. Both are written in the caller's transaction, so neither can outlive the other.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID recordAction(TenantId tenant, UUID orderId, StaffActionRecord action) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(action, "action");
        OrderStaffAction stored = actions.saveAndFlush(new OrderStaffAction(tenant, orderId, action.action(),
                action.reason(), action.note(), action.actorId(), action.refundId(), action.clientRequestId(),
                action.at()));
        AuditEvent event = action.action() == OrderAction.CANCEL_UNPAID || action.action() == OrderAction.CANCEL_PAID
                ? AuditEvent.ORDER_CANCELLED
                : AuditEvent.ORDER_REFUNDED;
        audit.record(event, orderId, orderNumberOf(tenant, orderId),
                AuditDetails.of(event)
                        .text("reasonCode", action.reason() == null ? null : action.reason().name())
                        .centavos("amountCentavos", action.amountCentavos())
                        .id("orderStaffActionId", stored.getId())
                        .build(),
                action.clientRequestId(), action.overrideGrantId());
        return stored.getId();
    }

    /** The number the order was known by, from this product's own row, never from request text. */
    private String orderNumberOf(TenantId tenant, UUID orderId) {
        return orders.findByIdAndRestaurantId(orderId, tenant.value()).map(Order::getOrderNumber).orElse(null);
    }

    /**
     * How many money actions this order has all time, and how many this restaurant has since {@code since}. The
     * per-order count is serialised by the order lock the caller already holds; the per-restaurant one is not, so
     * two orders acted on at once may both read the same number and overshoot the cap by one.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ActionCounts actionCounts(TenantId tenant, UUID orderId, Instant since) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(since, "since");
        return new ActionCounts(actions.countByRestaurantIdAndOrderId(tenant.value(), orderId),
                actions.countByRestaurantIdAndCreatedAtGreaterThanEqual(tenant.value(), since));
    }

    /**
     * The act this caller key already wrote for this restaurant, if any. Both write paths read it before anything
     * else, so a double-tapped confirm is a replay of the act rather than a refusal about the state it produced.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<StaffActionRef> findActionByClientRequestId(TenantId tenant, UUID clientRequestId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(clientRequestId, "clientRequestId");
        return actions.findByRestaurantIdAndClientRequestId(tenant.value(), clientRequestId)
                .map(action -> new StaffActionRef(action.getId(), action.getOrderId(), action.getAction(),
                        action.getRefundId()));
    }

    private Order locked(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return orders.lockByIdAndRestaurantId(orderId, tenant.value()).orElseThrow(OrderRules::orderNotFound);
    }

    private static void requireVersion(Order order, long expectedVersion) {
        if (order.getVersion() != expectedVersion) {
            throw OrderRules.orderChanged();
        }
    }

    private int nextSequence(TenantId tenant, UUID orderId) {
        return timeline.findFirstByRestaurantIdAndOrderIdOrderBySequenceDesc(tenant.value(), orderId)
                .map(last -> last.getSequence() + 1).orElse(1);
    }
}
