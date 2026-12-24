package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.RefundCalculator;
import ph.quickdish.api.discount.ServiceCharge;
import ph.quickdish.api.discount.StatutoryCalculation;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.ordering.OrderAction;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.ordering.OrderAmendment;
import ph.quickdish.api.ordering.OrderAmendment.LockedOrder;
import ph.quickdish.api.ordering.OrderAmendment.StaffActionRecord;
import ph.quickdish.api.ordering.OrderRules;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.payment.OrderRefundViews.Totals;
import ph.quickdish.api.payment.RefundOutcome.Disposition;
import ph.quickdish.api.payment.RefundStore.Counters;
import ph.quickdish.api.payment.RefundStore.SoldLine;
import ph.quickdish.api.promotion.PromotionReservationService;
import ph.quickdish.api.identity.OverrideService;
import ph.quickdish.api.identity.StaffPermission;
import ph.quickdish.api.shift.OpenShiftLookup;
import ph.quickdish.api.shift.ShiftRef;
import ph.quickdish.api.tab.TabActions;
import ph.quickdish.api.tab.TabPaymentRelease;
import ph.quickdish.api.tab.TabQuery;
import ph.quickdish.api.tab.TabRules;
import ph.quickdish.api.tab.TabShareFacts;
import ph.quickdish.api.tab.TabShareLine;
import ph.quickdish.api.tab.TabShareStatus;

/**
 * Cancelling an order and refunding its payment: the two acts that move money back to a diner.
 *
 * <p>Both are three steps and never one transaction around the provider call. Transaction A runs the eligibility
 * gates under the payment's and then the order's row lock, prices the refund as the difference between two stored
 * calculations, and commits the refund row before anything is sent, so an answer this product never hears is
 * recoverable. The provider is then called with no transaction open. Transaction B records what it said.
 *
 * <p>The one global lock order is refund row, then payment, then order. Transaction A holds no refund-row lock
 * because it inserts one, so it starts at the payment; transaction B takes the refund row and the payment and
 * never touches the order. That is what keeps a staff refund and a webhook settling a payment from deadlocking.
 *
 * <p>A cancel has two legs and only the fulfilment one is unconditional. The order's own gates — the restaurant,
 * the version, a cancellable status, the caps — refuse the whole operation. Every money gate instead drops the
 * money leg: the order is still cancelled, the kitchen still stops, the promotion capacity still comes back, and
 * the remaining refundable amount stays owed and visible rather than refused or waived. Tying the two together
 * would mean a restaurant that has run out of a dish cannot stop the cook for as long as the money leg is
 * impossible, which for a refund already in flight can be days.
 *
 * <p>Who may do either is two questions, not one. The endpoint rule admits the attempt, including from a member who
 * may only act under a manager's approval; this service then requires the permission the act really needs, which
 * for a cancel depends on whether the order carries a settled payment — something no path matcher can read. A
 * member holding only the override form and sending no token gets {@code override-required}, which is what tells
 * the console to ask a manager; a token that does not stand up gets {@code override-invalid} and a refusal row that
 * survives the rollback.
 */
@Service
public class RefundService {

    /** The reconciliation note that says a payment was refunded outside this product. */
    static final String EXTERNAL_REFUND = "EXTERNAL_REFUND";

    private static final Logger LOG = LoggerFactory.getLogger(RefundService.class);
    private static final String CURRENCY = "PHP";
    /** Money that was taken at the counter and is handed back out of the drawer rather than through a provider. */
    /** The provider name a counter payment carries. Read by OrderRefundQuery too, which has to know cash. */
    static final String CASH_PROVIDER = "CASH";
    private static final String PROVIDER_FAILED = "PROVIDER_FAILED";
    private static final int FAILURE_CODE_MAX = 40;
    private static final long RETRY_AFTER_SECONDS = 300;

    private final RefundRepository refunds;
    private final RefundStore store;
    private final RefundLineQuery lines;
    private final OrderRefundQuery refundQuery;
    private final PaymentRepository payments;
    private final PaymentGateway gateway;
    private final PaymentProperties paymentProperties;
    private final RefundProperties properties;
    private final RefundPolicy policy;
    private final PaymentExpiryService expiry;
    private final OrderAmendment orders;
    private final StatutoryDiscountService calculations;
    private final PromotionReservationService reservations;
    private final TabQuery tabs;
    private final TabActions tabActions;
    private final TabPaymentRelease tabRelease;
    private final QuickDishMetrics metrics;
    private final OverrideService overrides;
    private final OpenShiftLookup openShifts;
    private final AuditTrail audit;
    private final TransactionTemplate transaction;
    private final Clock clock;

    RefundService(RefundRepository refunds, RefundStore store, RefundLineQuery lines, OrderRefundQuery refundQuery,
            PaymentRepository payments, PaymentGateway gateway, PaymentProperties paymentProperties,
            RefundProperties properties, RefundPolicy policy, PaymentExpiryService expiry, OrderAmendment orders,
            StatutoryDiscountService calculations, PromotionReservationService reservations, TabQuery tabs,
            TabActions tabActions, TabPaymentRelease tabRelease, QuickDishMetrics metrics,
            OverrideService overrides, OpenShiftLookup openShifts, AuditTrail audit,
            PlatformTransactionManager transactionManager, Clock clock) {
        this.tabs = tabs;
        this.tabActions = tabActions;
        this.tabRelease = tabRelease;
        this.refunds = refunds;
        this.store = store;
        this.lines = lines;
        this.refundQuery = refundQuery;
        this.payments = payments;
        this.gateway = gateway;
        this.paymentProperties = paymentProperties;
        this.properties = properties;
        this.policy = policy;
        this.expiry = expiry;
        this.orders = orders;
        this.calculations = calculations;
        this.reservations = reservations;
        this.metrics = metrics;
        this.overrides = overrides;
        this.openShifts = openShifts;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    // ------------------------------------------------------------------------------------------ cancel

    /**
     * Cancels one order, refunding the whole remaining refundable amount when it was paid. Must be called without
     * a transaction: both paths open their own around the provider call.
     *
     * @return {@link Disposition#ACCEPTED} when the money leg is unfinished — its refund is still requested, or no
     *         refund was created and an amount is still owed — and {@link Disposition#DECIDED} when the cancel is
     *         done
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} for an order this restaurant does not
     *         have, {@code 409} for the refusals a cancel can reach, {@code 429} when the per-restaurant cap is
     *         exhausted
     */
    @PreAuthorize("hasAnyAuthority('PERM_ORDER_CANCEL_UNPAID', 'PERM_ORDER_CANCEL_PAID',"
            + " 'PERM_ORDER_CANCEL_PAID_VIA_OVERRIDE', 'PERM_PAYMENT_CASH_VOID',"
            + " 'PERM_PAYMENT_CASH_VOID_VIA_OVERRIDE')")
    public Disposition cancelOrder(UUID orderId, CancelOrderCommand command) {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();
        Plan plan = transaction.execute(status -> planCancel(tenant, orderId, command));
        return switch (Objects.requireNonNull(plan, "plan")) {
            case Plan.Replayed replayed -> replayed.disposition();
            case Plan.Unpaid unpaid -> cancelUnpaid(tenant, orderId, command, actor);
            case Plan.Paid paid -> cancelPaid(tenant, orderId, command, actor, paid.overrideGrantId());
        };
    }

    /**
     * Decides which shape this cancel is, answers a replay, and spends the per-restaurant cap. The per-order cap
     * is deliberately not applied: an order that reached it must still be cancellable, or a live ticket would sit
     * on the kitchen board that no staff action can remove.
     */
    private Plan planCancel(TenantId tenant, UUID orderId, CancelOrderCommand command) {
        Optional<Disposition> replay = replayedCancel(tenant, orderId, command.clientRequestId());
        if (replay.isPresent()) {
            return new Plan.Replayed(replay.get());
        }
        requireCaps(tenant, orderId, false);
        if (payments.findSettledByRestaurantIdAndOrderId(tenant.value(), orderId).size() > 1) {
            // A cancel reverses the whole bill, and a bill settled across several tenders has no single payment
            // to reverse: each refund targets one of them, with its own ceiling and possibly its own rail. Giving
            // back only one tender's worth would state the sale was unmade when most of the money is still held.
            throw RefundRules.allocationRequired("This bill was paid with more than one tender, so it can't be "
                    + "cancelled in one act. Refund each tender instead.");
        }
        Optional<Payment> payment = payments.findByRestaurantIdAndOrderId(tenant.value(), orderId);
        if (payment.isEmpty()) {
            // No payment row at all. A zero-pay order a promotion covered completely takes the paid flow, because
            // its reservations are redeemed and only a reversal gives that capacity back; an order that never
            // reached the kitchen has nothing redeemed, so the unpaid flow, which releases live holds, is right.
            return orders.lockedState(tenant, orderId).status() == OrderStatus.AWAITING_PAYMENT
                    ? unpaidPlan(command) : paidPlan(command, null);
        }
        // Rule 4 routes a cancel by the payment row, not by its status: an order whose session may still be open
        // has one to close, and closing it is the whole point of the unpaid flow.
        return payment.get().getStatus() == PaymentStatus.PAID ? paidPlan(command, payment.get())
                : unpaidPlan(command);
    }

    /**
     * Cancelling an order nobody paid for takes money from nobody, so the counter holds it outright and no
     * manager is involved. The check still runs: the matcher admits three authorities and only this knows which
     * of them the order in hand actually calls for.
     */
    private Plan unpaidPlan(CancelOrderCommand command) {
        overrides.require(StaffPermission.ORDER_CANCEL_UNPAID, command.managerOverrideToken());
        return new Plan.Unpaid(null);
    }

    /**
     * Cancelling a paid order sends money back, which is the act a manager has to stand behind. Which permission
     * it needs is decided from the payment being reversed: opening the drawer is its own sensitive act, with no
     * provider trail behind it, so cash needs {@code PAYMENT_CASH_VOID} rather than {@code ORDER_CANCEL_PAID}.
     * Both are {@code Y/Y/O/-} for the four roles, so no role's experience changes today, and phase 3's drawer
     * report can name every movement of physical cash.
     */
    private Plan paidPlan(CancelOrderCommand command, Payment payment) {
        StaffPermission permission = isCash(payment) ? StaffPermission.PAYMENT_CASH_VOID
                : StaffPermission.ORDER_CANCEL_PAID;
        return new Plan.Paid(overrides.require(permission, command.managerOverrideToken()).orElse(null));
    }

    /** Money taken at the counter, which reached no provider: the one fact both cash branches turn on. */
    private static boolean isCash(Payment payment) {
        return payment != null && CASH_PROVIDER.equals(payment.getProvider());
    }

    /**
     * The tender of an order this refund reverses, locked. A refund has always targeted one payment through
     * {@code order_refunds.payment_id}, and its ceiling is that payment's own amount less what it has already
     * refunded, which {@code RefundStore.Counters} has always computed. What mixed tender adds is only the
     * question of <em>which</em> payment: a bill settled by one tender answers it by itself, and a bill settled by
     * several has to be told.
     *
     * @param paymentId the tender the console named, or null
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409 refund-allocation-required} when the bill
     *         carries several tenders and none was named, {@code 404} for a payment that is not this bill's
     */
    private Payment lockTenderOfOrder(TenantId tenant, UUID orderId, UUID paymentId) {
        if (paymentId != null) {
            return payments.lockByRestaurantIdAndId(tenant.value(), paymentId)
                    .filter(payment -> orderId.equals(payment.getOrderId()))
                    .orElseThrow(CashRules::notFound);
        }
        if (payments.lockSettledByRestaurantIdAndOrderId(tenant.value(), orderId).size() > 1) {
            throw RefundRules.allocationRequired();
        }
        return payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId).orElse(null);
    }

    /** The same for one share of a tab. */
    private Payment lockTenderOfShare(TenantId tenant, UUID shareId, UUID paymentId) {
        if (paymentId != null) {
            return payments.lockByRestaurantIdAndId(tenant.value(), paymentId)
                    .filter(payment -> shareId.equals(payment.getTabShareId()))
                    .orElseThrow(CashRules::notFound);
        }
        if (payments.lockSettledByRestaurantIdAndTabShareId(tenant.value(), shareId).size() > 1) {
            throw RefundRules.allocationRequired();
        }
        return payments.lockByRestaurantIdAndTabShareId(tenant.value(), shareId).orElse(null);
    }

    /** The unpaid cancel is the expiry service's three steps: nothing is closed until the provider confirms it. */
    private Disposition cancelUnpaid(TenantId tenant, UUID orderId, CancelOrderCommand command, UUID actor) {
        PaymentExpiryService.StaffCancel cancel = new PaymentExpiryService.StaffCancel(command.expectedVersion(),
                actor, command.reasonCode(), command.note(), command.clientRequestId());
        PaymentExpiryService.Outcome outcome = expiry.expireUnpaidCheckout(tenant, orderId,
                PaymentExpiryService.Closure.CANCELLED_BY_STAFF, cancel);
        return switch (outcome) {
            case CLOSED -> Disposition.DECIDED;
            case PAID -> throw RefundRules.orderAlreadyPaid();
            case ONGOING -> throw RefundRules.orderPaymentLive();
        };
    }

    /**
     * The paid cancel: one decision, two effects, in one transaction plus the provider call. When a money gate
     * says no the same transaction does everything except the money, and the answer says what is still owed.
     */
    private Disposition cancelPaid(TenantId tenant, UUID orderId, CancelOrderCommand command, UUID actor,
            UUID overrideGrantId) {
        Written written = transaction.execute(status -> {
            Instant now = clock.instant();
            Payment payment = payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId).orElse(null);
            Optional<Disposition> replay = replayedCancel(tenant, orderId, command.clientRequestId());
            if (replay.isPresent()) {
                return Written.replayed(replay.get());
            }
            LockedOrder order = orders.lockedState(tenant, orderId);
            requireVersion(order, command.expectedVersion());
            if (!order.status().isCancellable()) {
                throw OrderRules.orderNotCancellable();
            }
            MoneyLeg leg = payment == null ? new MoneyLeg.None()
                    : moneyLeg(tenant, orderId, payment, order, RefundMode.FULL, null, List.of(), now, true);
            Refund refund = leg instanceof MoneyLeg.Requestable requestable
                    // A cancel names no drawer, so the void is resolved against the one that is open and refused
                    // when several are: the same rule, stated by its absence rather than guessed at.
                    ? write(tenant, orderId, payment, RefundMode.FULL, requestable.refund(), command.reasonCode(),
                            actor, command.clientRequestId(), null, now)
                    : null;
            orders.cancel(tenant, orderId, command.expectedVersion(), now);
            // A cancelled round is food the table will not be charged for, so the tab it hangs off owes that much
            // less. The running total is recomputed in this same transaction, because the tab's stored amount due
            // is what the diners and the split are shown: leaving it behind would keep charging for the cancelled
            // round and, since the view derives the service charge from it, inflate that too. An order that is no
            // round of a tab finds no tab and nothing happens.
            tabRelease.roundCancelled(tenant, orderId);
            // A cancelled order did not consume a limited campaign, so its redemptions go back to it whether or
            // not the money leg could run.
            reservations.reverse(tenant, orderId, now);
            orders.recordAction(tenant, orderId, new StaffActionRecord(OrderAction.CANCEL_PAID,
                    command.reasonCode(), command.note(), actor, refund == null ? null : refund.getId(),
                    command.clientRequestId(), now,
                    refund == null ? 0 : refund.getAmountCentavos(), overrideGrantId));
            return Written.committed(leg, refund,
                    providerCall(tenant, payment, order, refund, command.reasonCode()));
        });
        return finishCancel(tenant, Objects.requireNonNull(written, "written"));
    }

    private Disposition finishCancel(TenantId tenant, Written written) {
        if (written.replay() != null) {
            return written.replay();
        }
        if (written.leg() instanceof MoneyLeg.Dropped dropped) {
            LOG.info("A cancel left its money leg owed code={} owedCentavos={}", dropped.problemCode(),
                    dropped.owedCentavos());
            return Disposition.ACCEPTED;
        }
        if (written.providerCall() == null) {
            // Nothing to send: a zero-pay order, or a void that was settled on the spot.
            return Disposition.DECIDED;
        }
        // A provider rejection still answers that the cancel is done: the order is cancelled, the kitchen has
        // stopped, and the failed refund is loud in the order's own refund list.
        return settle(tenant, written.refundId(), written.providerCall()) == Settlement.UNDECIDED
                ? Disposition.ACCEPTED : Disposition.DECIDED;
    }

    // ------------------------------------------------------------------------------------------ refund

    /**
     * Refunds a paid order in full, by amount, or by line. Must be called without a transaction: it opens its own
     * around the provider call.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} for an order this restaurant does not
     *         have, {@code 409} for every refusal of the eligibility list, {@code 429} when either cap is exhausted
     */
    @PreAuthorize("hasAnyAuthority('PERM_ORDER_REFUND', 'PERM_ORDER_REFUND_VIA_OVERRIDE',"
            + " 'PERM_PAYMENT_CASH_VOID', 'PERM_PAYMENT_CASH_VOID_VIA_OVERRIDE')")
    public RefundOutcome createRefund(UUID orderId, RefundRequestCommand command) {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();
        Written written = transaction.execute(status -> {
            Instant now = clock.instant();
            Payment payment = lockTenderOfOrder(tenant, orderId, command.paymentId());
            Optional<UUID> replay = replayedRefund(tenant, orderId, command.clientRequestId());
            if (replay.isPresent()) {
                return Written.replayedRefund(replay.get());
            }
            // Before the version is judged and before anything moves: a member who needs a manager should be told
            // to fetch one, not told that the order changed. Which permission the act needs is read from the
            // payment being reversed, never from the request: giving cash back out of the drawer is its own
            // sensitive act, and no route matcher can read a payment's provider.
            UUID grantId = overrides.require(
                            isCash(payment) ? StaffPermission.PAYMENT_CASH_VOID : StaffPermission.ORDER_REFUND,
                            command.managerOverrideToken())
                    .orElse(null);
            LockedOrder order = orders.lockedState(tenant, orderId);
            requireVersion(order, command.expectedVersion());
            long refundable = payment == null ? 0 : store.counters(tenant, payment.getId()).refundableCentavos();
            // A cancelled order that still owes money gets past this deliberately, so its money leg can be
            // finished with a refund rather than with a second cancel.
            if (order.status() == OrderStatus.CANCELLED && refundable == 0) {
                throw OrderRules.orderCancelled();
            }
            if (payment == null) {
                throw RefundRules.orderNotPaid();
            }
            MoneyLeg leg = moneyLeg(tenant, orderId, payment, order, command.mode(), command.amountCentavos(),
                    command.lines(), now, false);
            requireCaps(tenant, orderId, true);
            if (!(leg instanceof MoneyLeg.Requestable requestable)) {
                throw new IllegalStateException("A refund's money gates never drop its only leg");
            }
            Refund refund = write(tenant, orderId, payment, command.mode(), requestable.refund(),
                    command.reasonCode(), actor, command.clientRequestId(), command.registerId(), now);
            if (store.counters(tenant, payment.getId()).refundableCentavos() == 0) {
                // Nothing of this order's money is left here, so the campaign did not sell it after all and its
                // redemptions go back (§6.5). A partial refund never reaches this line, and the reversal is
                // conditional on each row still being REDEEMED, so a later refund of the same order, or a cancel
                // after this one, changes nothing.
                reservations.reverse(tenant, orderId, now);
            }
            if (command.mode() == RefundMode.LINES) {
                // It writes no quantities of its own: the voided units live on this refund's own lines, so they
                // have exactly one source, and the board refetches on the hint it publishes after commit. The
                // units are passed along so the stock of a tracked product goes back with them.
                orders.voidLines(tenant, orderId, command.expectedVersion(), command.lines().stream()
                        .map(line -> new OrderAmendment.VoidedUnits(line.orderItemId(), line.quantity()))
                        .toList(), now);
            }
            orders.recordAction(tenant, orderId, new StaffActionRecord(action(command.mode()), command.reasonCode(),
                    command.note(), actor, refund.getId(), command.clientRequestId(), now,
                    refund.getAmountCentavos(), grantId));
            return Written.committed(leg, refund,
                    providerCall(tenant, payment, order, refund, command.reasonCode()));
        });
        return finishRefund(tenant, orderId, Objects.requireNonNull(written, "written"));
    }

    /**
     * Refunds one paid share of a tab. Must be called without a transaction: it opens its own around the provider
     * call, exactly as the order path does.
     *
     * <p>Every refund invariant that matters is a property of the payment — the refunded total, the deferred
     * reconcile trigger, the per-method eligibility window, the mode conflict and the remainder chain — and a
     * share has its own payment, so all of them hold unchanged. What this does <strong>not</strong> reuse is
     * {@link #createRefund}'s body, which is order-shaped at every line: it locks by order, reads the order's
     * status for its state gate, writes an action row whose order is mandatory, reverses that order's promotion
     * reservations and prices through the order's own facts. A share has none of those, so it has its own locking,
     * its own gate (the share's status), its own audit row in the tab's trail, and its own pricing subject.
     *
     * <p>It deliberately does not reverse any promotion: the rounds were cooked and their holds redeemed when the
     * food was placed, so giving a campaign's capacity back because one of four diners was refunded would hand
     * back capacity that was genuinely consumed.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} for a share this restaurant does not
     *         have, {@code 409} for every refusal of the eligibility list and for a line refund whose units are
     *         spread over more than one share, {@code 429} when the per-restaurant cap is exhausted
     */
    @PreAuthorize("hasAnyAuthority('PERM_TAB_SHARE_REFUND', 'PERM_TAB_SHARE_REFUND_VIA_OVERRIDE',"
            + " 'PERM_PAYMENT_CASH_VOID', 'PERM_PAYMENT_CASH_VOID_VIA_OVERRIDE')")
    public RefundOutcome createShareRefund(UUID tabId, UUID shareId, RefundRequestCommand command) {
        Objects.requireNonNull(tabId, "tabId");
        Objects.requireNonNull(shareId, "shareId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();
        Written written = transaction.execute(status -> {
            Instant now = clock.instant();
            // The lock order of this product, extended: refund row, then payment, then tab, then order. This
            // transaction inserts its refund row, so it starts at the payment.
            Payment payment = lockTenderOfShare(tenant, shareId, command.paymentId());
            Optional<UUID> replay = replayedShareRefund(tenant, shareId, command.clientRequestId());
            if (replay.isPresent()) {
                return Written.replayedRefund(replay.get());
            }
            UUID grantId = overrides.require(
                            isCash(payment) ? StaffPermission.PAYMENT_CASH_VOID
                                    : StaffPermission.TAB_SHARE_REFUND,
                            command.managerOverrideToken())
                    .orElse(null);
            TabShareFacts share = tabs.findShare(tenant, shareId)
                    .filter(facts -> facts.tabId().equals(tabId))
                    .orElseThrow(TabRules::notFound);
            if (share.status() != TabShareStatus.PAID) {
                throw TabRules.tabShareNotPayable();
            }
            if (payment == null) {
                throw RefundRules.orderNotPaid();
            }
            if (share.calculationSnapshotId() == null) {
                throw RefundRules.refundCalculationUnavailable();
            }
            long amount = shareRefundAmount(tenant, share, command);
            MoneyLeg leg = shareMoneyLeg(tenant, payment, share, command.mode(), amount, now, command);
            requireRestaurantCap(tenant);
            if (!(leg instanceof MoneyLeg.Requestable requestable)) {
                throw new IllegalStateException("A refund's money gates never drop its only leg");
            }
            UUID roundId = command.mode() == RefundMode.LINES ? shareLineRound(tenant, shareId, command) : null;
            Refund refund = writeShare(tenant, shareId, roundId, payment, command.mode(),
                    requestable.refund(), command.reasonCode(), actor, command.clientRequestId(),
                    command.registerId(), now);
            tabActions.recordRefund(tenant, tabId, shareId, command.reasonCode().name(), command.note(), actor,
                    refund.getId(), command.clientRequestId(), now, refund.getAmountCentavos(), grantId);
            if (command.mode() == RefundMode.LINES) {
                // The units leave the round's ticket exactly as they do on the order path, which is what stops
                // the cook making them and gives a tracked product's stock back.
                orders.voidLines(tenant, roundId, orders.lockedState(tenant, roundId).version(),
                        command.lines().stream()
                                .map(line -> new OrderAmendment.VoidedUnits(line.orderItemId(), line.quantity()))
                                .toList(), now);
            }
            return Written.committed(leg, refund, shareProviderCall(tenant, payment, share, refund,
                    command.reasonCode()));
        });
        return finishShareRefund(tenant, shareId, Objects.requireNonNull(written, "written"));
    }

    private RefundOutcome finishShareRefund(TenantId tenant, UUID shareId, Written written) {
        if (written.replay() != null) {
            return new RefundOutcome(Disposition.REPLAYED, shareView(tenant, shareId, written.refundId()));
        }
        if (written.providerCall() == null) {
            return new RefundOutcome(Disposition.DECIDED, shareView(tenant, shareId, written.refundId()));
        }
        Settlement settlement = settle(tenant, written.refundId(), written.providerCall());
        if (settlement == Settlement.REJECTED) {
            throw RefundRules.refundProviderRejected();
        }
        return new RefundOutcome(settlement == Settlement.UNDECIDED ? Disposition.ACCEPTED : Disposition.DECIDED,
                shareView(tenant, shareId, written.refundId()));
    }

    /**
     * What a share refund takes back. The three modes differ only here: a full refund takes everything still
     * refundable, an amount refund takes what was asked for, and a line refund takes the gross of the named
     * allocation rows — which is a whole number of units only because those units belong to exactly one share.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409 tab-line-shared} when the named units are
     *         spread over more than one share, or sit in a share that holds portions rather than whole units
     */
    private long shareRefundAmount(TenantId tenant, TabShareFacts share, RefundRequestCommand command) {
        Counters counters = store.counters(tenant, payments
                .findByRestaurantIdAndTabShareId(tenant.value(), share.shareId())
                .orElseThrow(RefundRules::orderNotPaid)
                .getId());
        return switch (command.mode()) {
            case FULL -> counters.refundableCentavos();
            case AMOUNT -> command.amountCentavos();
            case LINES -> namedLineGross(tenant, share, command);
        };
    }

    private long namedLineGross(TenantId tenant, TabShareFacts share, RefundRequestCommand command) {
        List<UUID> named = command.lines().stream().map(RefundRequestCommand.Line::orderItemId).toList();
        List<TabShareLine> lines = tabs.shareLines(tenant, share.shareId());
        long gross = 0;
        for (UUID orderItemId : named) {
            TabShareLine line = lines.stream()
                    .filter(candidate -> candidate.orderItemId().equals(orderItemId))
                    .filter(candidate -> candidate.quantity() != null)
                    .findFirst()
                    .orElseThrow(TabRules::tabLineShared);
            if (tabs.singleShareOf(tenant, line.orderId(), List.of(orderItemId))
                    .filter(share.shareId()::equals).isEmpty()) {
                // On an even split every share paid for part of that dish, so refunding it would mean one
                // provider refund per share that must all succeed or all be unwound.
                throw TabRules.tabLineShared();
            }
            gross = Math.addExact(gross, line.grossCentavos());
        }
        return gross;
    }

    /** The round whose ticket a line refund takes units off, which the single-share rule makes exactly one. */
    private UUID shareLineRound(TenantId tenant, UUID shareId, RefundRequestCommand command) {
        UUID first = command.lines().getFirst().orderItemId();
        return tabs.shareLines(tenant, shareId).stream()
                .filter(line -> line.orderItemId().equals(first))
                .map(TabShareLine::orderId)
                .findFirst()
                .orElseThrow(TabRules::tabLineShared);
    }

    /**
     * The money gates of a share refund. They are the payment's own gates, unchanged, because the payment being
     * refunded is the share's own: the only thing that differs is that there is no order status to consult and no
     * cancel to drop a leg for.
     */
    private MoneyLeg shareMoneyLeg(TenantId tenant, Payment payment, TabShareFacts share, RefundMode mode,
            long amountCentavos, Instant now, RefundRequestCommand command) {
        Counters counters = store.counters(tenant, payment.getId());
        if (payment.getStatus() != PaymentStatus.PAID) {
            throw RefundRules.orderNotPaid();
        }
        boolean cash = isCash(payment);
        // A cash payment has no provider identity and belongs to no credential set, both of which are true by
        // design rather than by fault, so neither refusal applies to it. A card payment's two refusals stand.
        if (EXTERNAL_REFUND.equals(payment.getReconciliationCode())
                || (!cash && (payment.getProviderPaymentId() == null
                        || payment.getEnvironment() != paymentProperties.environment()))) {
            LOG.error("A paid share cannot be refunded here paymentReference={}", share.paymentReference());
            throw RefundRules.refundUnavailable();
        }
        String method = payment.getPaymentMethod();
        if (!policy.isWithinWindow(method, payment.getPaidAt(), now)) {
            LOG.info("A share refund was refused as too old method={}", method);
            throw RefundRules.refundWindowClosed();
        }
        if (!policy.isRefundable(method)) {
            LOG.info("A share refund was refused for its method method={}", method);
            throw RefundRules.refundNotSupportedForMethod();
        }
        if (mode != RefundMode.FULL && !policy.allowsPartial(method, payment.getPaidAt(), now)) {
            throw RefundRules.partialRefundNotSupportedForMethod(
                    "This payment method allows full refunds only right now. Refund it in full instead.");
        }
        if (store.hasWaitingRefund(tenant, payment.getId())) {
            throw RefundRules.refundInProgress();
        }
        requireModeAgrees(tenant, payment.getId(), mode);
        if (amountCentavos > counters.refundableCentavos()) {
            throw RefundRules.refundExceedsRefundable(counters.refundableCentavos());
        }
        if (!cash && amountCentavos > 0 && amountCentavos < RefundRules.PROVIDER_MINIMUM_CENTAVOS) {
            LOG.info("A share refund was refused below the provider minimum amountCentavos={}", amountCentavos);
            throw RefundRules.refundBelowProviderMinimum();
        }
        return new MoneyLeg.Requestable(priceShare(tenant, share, payment, counters, mode, amountCentavos, now,
                command));
    }

    /**
     * Prices a share refund as an amount remainder against the share's own charged snapshot, which is how all
     * three modes are priced: a whole-bill or even share holds a fraction of a unit, and the per-unit rule refuses
     * those, so the amount is the only thing the modes differ in.
     *
     * <p>The service charge goes back in the same proportion as the amount it was charged on, allocated from what
     * is left of it rather than recomputed, exactly as the order path prorates it.
     */
    private PricedRefund priceShare(TenantId tenant, TabShareFacts share, Payment payment, Counters counters,
            RefundMode mode, long amountCentavos, Instant now, RefundRequestCommand command) {
        UUID chainHead = store.chainHeadSnapshotId(tenant, payment.getId())
                .orElse(share.calculationSnapshotId());
        long serviceChargeRemaining = store.shareServiceCharge(tenant, share.shareId()).remainingCentavos();
        long foodRefundable = Math.subtractExact(counters.refundableCentavos(), serviceChargeRemaining);
        long serviceCharge = switch (mode) {
            case FULL -> serviceChargeRemaining;
            case AMOUNT -> ServiceCharge.share(serviceChargeRemaining, amountCentavos,
                    counters.refundableCentavos());
            case LINES -> ServiceCharge.share(serviceChargeRemaining, Math.min(amountCentavos, foodRefundable),
                    foodRefundable);
        };
        long food = switch (mode) {
            case FULL -> foodRefundable;
            case AMOUNT -> Math.subtractExact(amountCentavos, serviceCharge);
            case LINES -> Math.min(amountCentavos, foodRefundable);
        };
        StatutoryDiscountService.RefundRemainder remainder = calculations.recordRefundRemainderForShare(tenant,
                share.shareId(), chainHead, food, now);
        return new PricedRefund(Math.addExact(remainder.amountCentavos(), serviceCharge),
                remainder.grossCentavos(), remainder.merchantDiscountCentavos(), remainder.vatExemptCentavos(),
                remainder.statutoryDiscountCentavos(), serviceCharge, remainder.snapshotId(),
                mode == RefundMode.LINES
                        ? shareRefundLines(tenant, share, command, remainder.amountCentavos())
                        : List.of());
    }

    /**
     * The units a share line refund takes back, priced by the share's own allocation: each line's gross is what
     * that share paid of it, and the refund's food amount is spread across them by one cumulative allocation, so
     * the line amounts sum to it exactly. The service charge belongs to the refund rather than to any one line.
     */
    private List<RefundStore.RefundLine> shareRefundLines(TenantId tenant, TabShareFacts share,
            RefundRequestCommand command, long foodAmountCentavos) {
        List<TabShareLine> allocation = tabs.shareLines(tenant, share.shareId());
        List<RefundRequestCommand.Line> named = command.lines();
        List<Long> gross = new ArrayList<>(named.size());
        for (RefundRequestCommand.Line line : named) {
            gross.add(allocation.stream()
                    .filter(candidate -> candidate.orderItemId().equals(line.orderItemId()))
                    .mapToLong(TabShareLine::grossCentavos)
                    .findFirst()
                    .orElseThrow(TabRules::tabLineShared));
        }
        List<Long> amounts = RefundCalculator.lineAmountCentavos(foodAmountCentavos, gross);
        List<RefundStore.RefundLine> priced = new ArrayList<>(named.size());
        for (int index = 0; index < named.size(); index++) {
            priced.add(new RefundStore.RefundLine(named.get(index).orderItemId(), named.get(index).quantity(),
                    gross.get(index), amounts.get(index)));
        }
        return List.copyOf(priced);
    }

    /** Commits the share's refund row before anything is sent, exactly as the order path does. */
    private Refund writeShare(TenantId tenant, UUID shareId, UUID roundId, Payment payment, RefundMode mode,
            PricedRefund priced, OrderActionReason reasonCode, UUID actor, UUID clientRequestId, UUID registerId,
            Instant now) {
        String providerReason = policy.providerReason(reasonCode);
        if (isCash(payment) && priced.amountCentavos() > 0) {
            ShiftRef shift = openShifts.requireOpenForTerminal(tenant, registerId);
            Refund cash = refunds.saveAndFlush(Refund.settledCashForShare(tenant, shareId, roundId,
                    payment.getId(), priced.resultingSnapshotId(), mode, priced.amountCentavos(),
                    priced.grossCentavos(), priced.merchantDiscountCentavos(), priced.vatExemptCentavos(),
                    priced.statutoryDiscountCentavos(), priced.serviceChargeCentavos(), CURRENCY, reasonCode,
                    actor, clientRequestId, payment.getProvider(), payment.getEnvironment(), providerReason,
                    shift, now));
            if (roundId != null) {
                store.insertLines(tenant, roundId, cash.getId(), priced.lines(), now);
            }
            store.recordCashRefund(tenant, payment.getId(), priced.amountCentavos(), now);
            metrics.refundRequested(mode.name());
            metrics.refundSettled(RefundStatus.SUCCEEDED.name());
            recordCashVoided(cash, payment, "TAB_SHARE", reasonCode, clientRequestId);
            LOG.info("Cash share refund committed refundId={} mode={} amountCentavos={}", cash.getId(), mode,
                    priced.amountCentavos());
            return cash;
        }
        Refund refund = priced.amountCentavos() == 0
                ? Refund.settledVoidForShare(tenant, shareId, roundId, payment.getId(),
                        priced.resultingSnapshotId(), mode,
                        priced.grossCentavos(), priced.merchantDiscountCentavos(), priced.vatExemptCentavos(),
                        priced.statutoryDiscountCentavos(), priced.serviceChargeCentavos(), CURRENCY, reasonCode,
                        actor, clientRequestId, payment.getProvider(), payment.getEnvironment(), providerReason,
                        now)
                : Refund.requestedForShare(tenant, shareId, roundId, payment.getId(),
                        priced.resultingSnapshotId(), mode,
                        priced.amountCentavos(), priced.grossCentavos(), priced.merchantDiscountCentavos(),
                        priced.vatExemptCentavos(), priced.statutoryDiscountCentavos(),
                        priced.serviceChargeCentavos(), CURRENCY, reasonCode, actor, clientRequestId,
                        payment.getProvider(), payment.getEnvironment(), providerReason, now,
                        now.plus(properties.lease()), now.plus(properties.initialBackoff()));
        Refund stored = refunds.saveAndFlush(refund);
        if (roundId != null) {
            // The units this refund took back, recorded against the round they leave, which is the one place a
            // voided unit lives and what the kitchen board refetches on.
            store.insertLines(tenant, roundId, stored.getId(), priced.lines(), now);
        }
        if (priced.amountCentavos() == 0) {
            store.recordVoid(tenant, payment.getId(), now);
        } else {
            store.addPending(tenant, payment.getId(), priced.amountCentavos(), now);
        }
        metrics.refundRequested(mode.name());
        LOG.info("Share refund committed refundId={} mode={} amountCentavos={} serviceChargeCentavos={}",
                stored.getId(), mode, priced.amountCentavos(), priced.serviceChargeCentavos());
        return stored;
    }

    private CreateRefundCommand shareProviderCall(TenantId tenant, Payment payment, TabShareFacts share,
            Refund refund, OrderActionReason reasonCode) {
        if (refund == null || refund.getAmountCentavos() == 0 || isCash(payment)) {
            return null;
        }
        return new CreateRefundCommand(tenant, payment.getEnvironment(), refund.getId(),
                payment.getProviderPaymentId(), payment.getPaymentMethod(), refund.getAmountCentavos(),
                policy.providerReason(reasonCode), share.paymentReference());
    }

    /**
     * A share refund whose caller key already named one returns that refund. The key lives on the tab's own
     * action row, which is where a tab act is recorded.
     */
    private Optional<UUID> replayedShareRefund(TenantId tenant, UUID shareId, UUID clientRequestId) {
        return tabActions.findRefundByClientRequestId(tenant, clientRequestId).map(action -> {
            if (!shareId.equals(action.shareId()) || action.refundId() == null) {
                throw RefundRules.requestKeyReused();
            }
            return action.refundId();
        });
    }

    /** The per-restaurant cap only: a share has no per-order trail to count, and its tab must stay settleable. */
    private void requireRestaurantCap(TenantId tenant) {
        long inWindow = store.moneyActionsSince(tenant, hourAgo());
        if (inWindow >= properties.caps().perRestaurantPerHour()) {
            LOG.warn("A restaurant's money-action cap is exhausted actionsInWindow={}", inWindow);
            throw RefundRules.rateLimited(RETRY_AFTER_SECONDS);
        }
    }

    private OrderRefundViews.Refund shareView(TenantId tenant, UUID shareId, UUID refundId) {
        List<OrderRefundViews.Refund> all = transaction.execute(status ->
                refundQuery.refundsForShare(tenant, shareId));
        return Objects.requireNonNull(all, "refunds").stream()
                .filter(refund -> refund.id().equals(refundId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("A refund is missing from its own share"));
    }

    private RefundOutcome finishRefund(TenantId tenant, UUID orderId, Written written) {
        if (written.replay() != null) {
            return new RefundOutcome(Disposition.REPLAYED, view(tenant, orderId, written.refundId()));
        }
        if (written.providerCall() == null) {
            // A refund of nothing is a void: it was settled on the spot and the provider is never called.
            return new RefundOutcome(Disposition.DECIDED, view(tenant, orderId, written.refundId()));
        }
        Settlement settlement = settle(tenant, written.refundId(), written.providerCall());
        if (settlement == Settlement.REJECTED) {
            throw RefundRules.refundProviderRejected();
        }
        return new RefundOutcome(settlement == Settlement.UNDECIDED ? Disposition.ACCEPTED : Disposition.DECIDED,
                view(tenant, orderId, written.refundId()));
    }

    // ------------------------------------------------------------------------------------------ the gates

    /**
     * The money gates: whether this payment can be refunded now, and for how much. On a refund a failure refuses
     * the call, because the money <em>is</em> the request; on a cancel it drops the money leg instead, and the
     * order is still cancelled.
     */
    private MoneyLeg moneyLeg(TenantId tenant, UUID orderId, Payment payment, LockedOrder order, RefundMode mode,
            Long amountCentavos, List<RefundRequestCommand.Line> requested, Instant now, boolean cancelling) {
        Counters counters = store.counters(tenant, payment.getId());
        if (payment.getStatus() != PaymentStatus.PAID) {
            return refuse(cancelling, RefundRules::orderNotPaid, "order-not-paid", counters);
        }
        boolean cash = isCash(payment);
        if (!cash && payment.getProviderPaymentId() == null) {
            LOG.error("A paid payment carries no provider payment id, so it cannot be refunded orderNumber={}",
                    order.orderNumber());
            return refuse(cancelling, RefundRules::refundUnavailable, "refund-unavailable", counters);
        }
        if (EXTERNAL_REFUND.equals(payment.getReconciliationCode())) {
            LOG.warn("A payment refunded outside QuickDish cannot be refunded here providerPaymentId={}",
                    ProviderIds.mask(payment.getProviderPaymentId()));
            return refuse(cancelling, RefundRules::refundUnavailable, "refund-unavailable", counters);
        }
        // Cash belongs to no credential set, so this comparison says nothing about it: a deployment that switches
        // between TEST and LIVE must not make yesterday's cash unrefundable. The guard reads the payment's own
        // provider, never the request, so neither refusal can be bypassed by a caller.
        if (!cash && payment.getEnvironment() != paymentProperties.environment()) {
            LOG.error("A payment of the other payment environment cannot be refunded providerPaymentId={}",
                    ProviderIds.mask(payment.getProviderPaymentId()));
            return refuse(cancelling, RefundRules::refundUnavailable, "refund-unavailable", counters);
        }
        String method = payment.getPaymentMethod();
        if (!policy.isWithinWindow(method, payment.getPaidAt(), now)) {
            LOG.info("A refund was refused as too old method={}", method);
            return refuse(cancelling, RefundRules::refundWindowClosed, "refund-window-closed", counters);
        }
        if (!policy.isRefundable(method)) {
            LOG.info("A refund was refused for its method method={}", method);
            return refuse(cancelling, RefundRules::refundNotSupportedForMethod, "refund-not-supported-for-method",
                    counters);
        }
        // A cancel is always a full refund, and every stored method allows one immediately, so the partial rule
        // can never block one.
        if (!cancelling && mode != RefundMode.FULL && !policy.allowsPartial(method, payment.getPaidAt(), now)) {
            LOG.info("A partial refund was refused for its method method={}", method);
            throw RefundRules.partialRefundNotSupportedForMethod(
                    "This payment method allows full refunds only right now. Refund it in full instead.");
        }
        if (store.hasWaitingRefund(tenant, payment.getId())) {
            return refuse(cancelling, RefundRules::refundInProgress, "refund-in-progress", counters);
        }
        if (!cancelling) {
            requireModeAgrees(tenant, payment.getId(), mode);
        }
        StatutoryCalculation charged = chargedCalculation(tenant, orderId, order);
        if (charged.payableCentavos() > properties.maxOrderPayable()
                || charged.grossCentavos() > properties.maxOrderGross()) {
            LOG.error("An order is above the refund arithmetic guard orderNumber={} payableCentavos={}",
                    order.orderNumber(), charged.payableCentavos());
            return refuse(cancelling, RefundRules::refundOrderTooLarge, "refund-order-too-large", counters);
        }
        if (mode == RefundMode.AMOUNT && amountCentavos != null
                && amountCentavos > counters.refundableCentavos()) {
            // A stated amount is refused before the calculator is entered, because the remaining payable is what
            // it would be priced against: handing the calculator more than that is a fault, not a refusal, and
            // would surface as a 500 rather than as this order's own number.
            throw RefundRules.refundExceedsRefundable(counters.refundableCentavos());
        }
        PricedRefund priced = price(tenant, orderId, payment, counters, mode, amountCentavos, requested, now);
        if (priced.amountCentavos() > counters.refundableCentavos()) {
            throw RefundRules.refundExceedsRefundable(counters.refundableCentavos());
        }
        // The hundred-centavo minimum is a fact about PayMongo. A drawer has no minimum: a peso can be handed back.
        if (!cash && priced.amountCentavos() > 0
                && priced.amountCentavos() < RefundRules.PROVIDER_MINIMUM_CENTAVOS) {
            LOG.info("A refund was refused below the provider minimum amountCentavos={}", priced.amountCentavos());
            return refuse(cancelling, RefundRules::refundBelowProviderMinimum, "refund-below-provider-minimum",
                    counters);
        }
        if (priced.amountCentavos() == 0 && mode == RefundMode.AMOUNT) {
            // The request schema forbids a zero amount, so only stored data could produce one here.
            throw RefundRules.refundBelowProviderMinimum();
        }
        return new MoneyLeg.Requestable(priced);
    }

    /** A money gate refused: a refund says so, a cancel drops the leg and leaves the amount owed and visible. */
    private MoneyLeg refuse(boolean cancelling, Supplier<RuntimeException> refusal, String problemCode,
            Counters counters) {
        if (!cancelling) {
            throw refusal.get();
        }
        return new MoneyLeg.Dropped(problemCode, counters.refundableCentavos());
    }

    private void requireModeAgrees(TenantId tenant, UUID paymentId, RefundMode mode) {
        if (mode == RefundMode.FULL) {
            // It needs no definition of which units, so it conflicts with no mode and establishes none.
            return;
        }
        store.establishedMode(tenant, paymentId)
                .filter(established -> established != mode)
                .ifPresent(established -> {
                    throw RefundRules.refundModeConflict(established == RefundMode.LINES
                            ? "This order already has item refunds, so amounts aren't available."
                            : "This order already has amount refunds, so items aren't available.");
                });
    }

    /**
     * Spends the money-action caps, counted from the order's own trail rather than from memory, so they are per
     * restaurant rather than per process and survive a restart.
     *
     * @param includingPerOrder false for a cancel. The per-restaurant cap has a one-hour window, so "try again
     *        later" is a real remedy; the per-order cap has none, and an order that reached it must still be
     *        cancellable or a live ticket would sit on the board that no staff action can remove
     */
    private void requireCaps(TenantId tenant, UUID orderId, boolean includingPerOrder) {
        OrderAmendment.ActionCounts counts = orders.actionCounts(tenant, orderId, hourAgo());
        if (includingPerOrder && counts.forThisOrder() >= properties.caps().perOrder()) {
            throw RefundRules.rateLimited(RETRY_AFTER_SECONDS);
        }
        if (counts.forThisRestaurantInWindow() >= properties.caps().perRestaurantPerHour()) {
            LOG.warn("A restaurant's money-action cap is exhausted actionsInWindow={}",
                    counts.forThisRestaurantInWindow());
            throw RefundRules.rateLimited(RETRY_AFTER_SECONDS);
        }
    }

    private Instant hourAgo() {
        return clock.instant().minus(Duration.ofHours(1));
    }

    private static void requireVersion(LockedOrder order, long expectedVersion) {
        if (order.version() != expectedVersion) {
            throw OrderRules.orderChanged();
        }
    }

    // ------------------------------------------------------------------------------------------ pricing

    /**
     * Prices the refund as the difference between the order's current remainder and the one this refund leaves,
     * and spreads that amount across the units it takes back. The remainder is written as its own calculation
     * snapshot; the order's charged snapshot is never touched, because what was charged is history.
     *
     * <h2>The service charge rule</h2>
     *
     * <p>The service charge goes back in the same proportion as the amount it was charged on, allocated from what
     * is left of it rather than recomputed, which is exactly how {@code RefundCalculator} prorates the merchant
     * discount, the VAT a claim removed and the statutory discount. The proportion is read from the mode:
     * <ul>
     *   <li><strong>Full</strong>: everything still refundable goes back, so the whole remaining charge does.</li>
     *   <li><strong>By amount</strong>: the amount a staff member named is what the diner gets back in total, so
     *       it is split between the remaining food and drink and the remaining service charge in proportion. A
     *       staff member typing the remaining refundable amount therefore returns both in full.</li>
     *   <li><strong>By line</strong>: the lines give back food and drink, and the charge follows the share of the
     *       remaining food and drink payable they took.</li>
     * </ul>
     *
     * <p>Every one of the three is one half-up allocation of the <em>remaining</em> charge, so successive refunds
     * telescope: they can never add up to more than was charged, and the one that takes the last of the base
     * returns exactly the last of the charge. Only the food and drink part enters the statutory calculator, so the
     * refund arithmetic and its charged-reproduction self-check are untouched by this feature.
     */
    private PricedRefund price(TenantId tenant, UUID orderId, Payment payment, Counters counters, RefundMode mode,
            Long amountCentavos, List<RefundRequestCommand.Line> requested, Instant now) {
        UUID chainHead = store.chainHeadSnapshotId(tenant, payment.getId())
                .orElseGet(() -> chargedSnapshotId(tenant, orderId));
        List<SoldLine> sold = store.soldLines(tenant, orderId);
        Map<UUID, Integer> refundable = lines.refundableQuantities(tenant, orderId);
        Map<UUID, Integer> units = switch (mode) {
            case FULL -> fullUnits(sold, refundable);
            case AMOUNT -> Map.of();
            case LINES -> requestedUnits(requested, refundable);
        };
        long serviceChargeRemaining = store.serviceCharge(tenant, orderId).remainingCentavos();
        // What is refundable is the remaining food and drink plus the remaining service charge, so the food part
        // of a full or by-amount refund is the named total less the charge's own share of it.
        long foodRefundable = Math.subtractExact(counters.refundableCentavos(), serviceChargeRemaining);
        long requestedServiceCharge = switch (mode) {
            case FULL -> serviceChargeRemaining;
            case AMOUNT -> ServiceCharge.share(serviceChargeRemaining, amountCentavos,
                    counters.refundableCentavos());
            case LINES -> 0;
        };
        Long foodAmount = switch (mode) {
            case FULL -> foodRefundable;
            case AMOUNT -> Math.subtractExact(amountCentavos, requestedServiceCharge);
            case LINES -> null;
        };
        StatutoryDiscountService.RefundRemainder remainder = mode == RefundMode.LINES
                ? calculations.recordRefundRemainder(tenant, orderId, chainHead, remaining(sold, refundable, units),
                        null, now)
                : calculations.recordRefundRemainder(tenant, orderId, chainHead, null, foodAmount, now);
        long serviceCharge = mode == RefundMode.LINES
                ? ServiceCharge.share(serviceChargeRemaining, remainder.amountCentavos(), foodRefundable)
                : requestedServiceCharge;
        return new PricedRefund(Math.addExact(remainder.amountCentavos(), serviceCharge),
                remainder.grossCentavos(),
                remainder.merchantDiscountCentavos(), remainder.vatExemptCentavos(),
                remainder.statutoryDiscountCentavos(), serviceCharge, remainder.snapshotId(),
                // The line amounts carry the food and drink only: each one is what that dish gave back, and the
                // service charge belongs to the refund rather than to any one line.
                refundLines(sold, units, remainder.amountCentavos()));
    }

    /** A full refund takes back every unit still refundable, whichever mode the earlier refunds used. */
    private static Map<UUID, Integer> fullUnits(List<SoldLine> sold, Map<UUID, Integer> refundable) {
        Map<UUID, Integer> units = new LinkedHashMap<>();
        for (SoldLine line : sold) {
            int left = refundable.getOrDefault(line.orderItemId(), 0);
            if (left > 0) {
                units.put(line.orderItemId(), left);
            }
        }
        return units;
    }

    private static Map<UUID, Integer> requestedUnits(List<RefundRequestCommand.Line> requested,
            Map<UUID, Integer> refundable) {
        Map<UUID, Integer> units = new LinkedHashMap<>();
        for (RefundRequestCommand.Line line : requested) {
            int left = refundable.getOrDefault(line.orderItemId(), -1);
            if (left < line.quantity()) {
                throw RefundRules.refundLineUnknown();
            }
            units.put(line.orderItemId(), line.quantity());
        }
        return units;
    }

    /** What the diner keeps after this refund, every line of the order present, which is what prices a line mode. */
    private static Map<UUID, Integer> remaining(List<SoldLine> sold, Map<UUID, Integer> refundable,
            Map<UUID, Integer> units) {
        Map<UUID, Integer> left = new HashMap<>();
        for (SoldLine line : sold) {
            left.put(line.orderItemId(), refundable.getOrDefault(line.orderItemId(), 0)
                    - units.getOrDefault(line.orderItemId(), 0));
        }
        return left;
    }

    /**
     * The units this refund takes back, priced by the one per-line rule: each line's gross is its sold unit amount
     * times the units, and the refund's own amount is spread across them by one cumulative allocation, so the line
     * amounts sum to it exactly by construction rather than by luck.
     */
    private static List<RefundStore.RefundLine> refundLines(List<SoldLine> sold, Map<UUID, Integer> units,
            long amountCentavos) {
        if (units.isEmpty()) {
            return List.of();
        }
        List<SoldLine> taken = sold.stream().filter(line -> units.containsKey(line.orderItemId())).toList();
        List<Long> gross = taken.stream()
                .map(line -> RefundCalculator.lineGrossCentavos(line.lineTotalCentavos(), line.quantity(),
                        units.get(line.orderItemId())))
                .toList();
        List<Long> amounts = RefundCalculator.lineAmountCentavos(amountCentavos, gross);
        List<RefundStore.RefundLine> priced = new ArrayList<>(taken.size());
        for (int index = 0; index < taken.size(); index++) {
            SoldLine line = taken.get(index);
            priced.add(new RefundStore.RefundLine(line.orderItemId(), units.get(line.orderItemId()),
                    gross.get(index), amounts.get(index)));
        }
        return priced;
    }

    private StatutoryCalculation chargedCalculation(TenantId tenant, UUID orderId, LockedOrder order) {
        return calculations.findCurrentCalculation(tenant, orderId)
                .orElseThrow(() -> {
                    LOG.error("An order has no stored calculation, so no refund can be priced orderNumber={}",
                            order.orderNumber());
                    return RefundRules.refundCalculationUnavailable();
                })
                .calculation();
    }

    /** A paid order's current snapshot is its charged one: the database requires the two pointers to be equal. */
    private UUID chargedSnapshotId(TenantId tenant, UUID orderId) {
        return calculations.findCurrentCalculation(tenant, orderId)
                .orElseThrow(RefundRules::refundCalculationUnavailable)
                .snapshotId();
    }

    // ------------------------------------------------------------------------------------------ writing

    /**
     * Commits the refund before anything is sent. A refund of nothing is still recorded, as a void: it never
     * reaches the provider, is settled on the spot, and still takes its units off the ticket, because the cook has
     * to stop making them and it is still a staff decision with an actor and a reason.
     */
    private Refund write(TenantId tenant, UUID orderId, Payment payment, RefundMode mode, PricedRefund priced,
            OrderActionReason reasonCode, UUID actor, UUID clientRequestId, UUID registerId, Instant now) {
        String providerReason = policy.providerReason(reasonCode);
        if (isCash(payment) && priced.amountCentavos() > 0) {
            return writeCash(tenant, orderId, payment, mode, priced, reasonCode, actor, clientRequestId,
                    providerReason, registerId, now);
        }
        Refund refund = priced.amountCentavos() == 0
                ? Refund.settledVoid(tenant, orderId, payment.getId(), priced.resultingSnapshotId(), mode,
                        priced.grossCentavos(), priced.merchantDiscountCentavos(), priced.vatExemptCentavos(),
                        priced.statutoryDiscountCentavos(), priced.serviceChargeCentavos(), CURRENCY, reasonCode,
                        actor, clientRequestId,
                        payment.getProvider(), payment.getEnvironment(), providerReason, now)
                : Refund.requested(tenant, orderId, payment.getId(), priced.resultingSnapshotId(), mode,
                        priced.amountCentavos(), priced.grossCentavos(), priced.merchantDiscountCentavos(),
                        priced.vatExemptCentavos(), priced.statutoryDiscountCentavos(),
                        priced.serviceChargeCentavos(), CURRENCY, reasonCode, actor,
                        clientRequestId, payment.getProvider(), payment.getEnvironment(), providerReason, now,
                        now.plus(properties.lease()), now.plus(properties.initialBackoff()));
        Refund stored = refunds.saveAndFlush(refund);
        store.insertLines(tenant, orderId, stored.getId(), priced.lines(), now);
        if (priced.amountCentavos() == 0) {
            store.recordVoid(tenant, payment.getId(), now);
        } else {
            store.addPending(tenant, payment.getId(), priced.amountCentavos(), now);
        }
        metrics.refundRequested(mode.name());
        LOG.info("Refund committed refundId={} mode={} amountCentavos={} serviceChargeCentavos={}", stored.getId(),
                mode, priced.amountCentavos(), priced.serviceChargeCentavos());
        return stored;
    }

    /**
     * Cash out of the drawer: the money leaves inside this transaction, so the row is written already succeeded,
     * the payment's refunded total moves with it and no provider is ever called. Every amount component, the
     * resulting snapshot, the refund lines, the by-line restock and the credit note on the receipt are the shipped
     * refund machinery, unchanged — which is the whole point of reusing {@code order_refunds} for cash.
     */
    private Refund writeCash(TenantId tenant, UUID orderId, Payment payment, RefundMode mode, PricedRefund priced,
            OrderActionReason reasonCode, UUID actor, UUID clientRequestId, String providerReason, UUID registerId,
            Instant now) {
        // The open drawer the money leaves, locked for the rest of this transaction. Without one there is no
        // drawer to take cash out of, and the refund is refused rather than recorded against nothing.
        ShiftRef shift = openShifts.requireOpenForTerminal(tenant, registerId);
        Refund stored = refunds.saveAndFlush(Refund.settledCash(tenant, orderId, payment.getId(),
                priced.resultingSnapshotId(), mode, priced.amountCentavos(), priced.grossCentavos(),
                priced.merchantDiscountCentavos(), priced.vatExemptCentavos(),
                priced.statutoryDiscountCentavos(), priced.serviceChargeCentavos(), CURRENCY, reasonCode, actor,
                clientRequestId, payment.getProvider(), payment.getEnvironment(), providerReason, shift, now));
        store.insertLines(tenant, orderId, stored.getId(), priced.lines(), now);
        store.recordCashRefund(tenant, payment.getId(), priced.amountCentavos(), now);
        metrics.refundRequested(mode.name());
        metrics.refundSettled(RefundStatus.SUCCEEDED.name());
        recordCashVoided(stored, payment, "ORDER", reasonCode, clientRequestId);
        LOG.info("Cash refund committed refundId={} mode={} amountCentavos={}", stored.getId(), mode,
                priced.amountCentavos());
        return stored;
    }

    /** Opening the drawer is the act phase 3's variance report has to be able to name, so the trail records it. */
    private void recordCashVoided(Refund refund, Payment payment, String subjectKind, OrderActionReason reasonCode,
            UUID clientRequestId) {
        audit.record(AuditEvent.CASH_PAYMENT_VOIDED, payment.getId(), null,
                AuditDetails.of(AuditEvent.CASH_PAYMENT_VOIDED)
                        .text("reasonCode", reasonCode.name())
                        .centavos("amountCentavos", refund.getAmountCentavos())
                        .text("subjectKind", subjectKind)
                        .build(),
                clientRequestId, null);
    }

    /** What the provider must be told, or null when there is nothing to send it. */
    private CreateRefundCommand providerCall(TenantId tenant, Payment payment, LockedOrder order, Refund refund,
            OrderActionReason reasonCode) {
        if (refund == null || refund.getAmountCentavos() == 0 || isCash(payment)) {
            // Cash was handed back when the row was written; there is nothing in flight and nobody to tell.
            return null;
        }
        return new CreateRefundCommand(tenant, payment.getEnvironment(), refund.getId(),
                payment.getProviderPaymentId(), payment.getPaymentMethod(), refund.getAmountCentavos(),
                policy.providerReason(reasonCode), order.orderNumber());
    }

    // ------------------------------------------------------------------------------------------ settling

    /** What the provider's answer, or the absence of one, did to the refund row. */
    private enum Settlement {
        /** The provider decided: the row is succeeded or pending. */
        DECIDED,
        /** The provider refused: the row is failed, and another refund may be created. */
        REJECTED,
        /** No decision was heard, or it could not be recorded: the row stays requested for the safety net. */
        UNDECIDED
    }

    private Settlement settle(TenantId tenant, UUID refundId, CreateRefundCommand command) {
        ProviderRefund answer;
        try {
            answer = gateway.createRefund(command);
        } catch (PaymentGatewayException failure) {
            LOG.warn("A refund could not be sent kind={} code={}", failure.kind(), failure.failureCode());
            if (failure.kind() != PaymentGatewayException.Kind.REJECTED) {
                // Committed and nothing is lost: the safety net reads the payment's refunds and finishes it.
                return Settlement.UNDECIDED;
            }
            String code = shortCode(failure.failureCode());
            transaction.executeWithoutResult(status -> fail(tenant, refundId, code, clock.instant()));
            metrics.refundFailed(code);
            metrics.refundSettled(RefundStatus.FAILED.name());
            return Settlement.REJECTED;
        }
        try {
            transaction.executeWithoutResult(status -> apply(tenant, refundId, answer, clock.instant()));
        } catch (RuntimeException broken) {
            LOG.error("A refund answer could not be recorded cause={}", broken.getClass().getSimpleName());
            return Settlement.UNDECIDED;
        }
        metrics.refundSettled(answer.status().name());
        if (answer.status() == RefundStatus.FAILED) {
            metrics.refundFailed(PROVIDER_FAILED);
            return Settlement.REJECTED;
        }
        return Settlement.DECIDED;
    }

    /** Transaction B: the refund row first, then the payment whose counters it moves. The order is never touched. */
    private void apply(TenantId tenant, UUID refundId, ProviderRefund answer, Instant now) {
        Refund refund = lockedRefund(tenant, refundId);
        if (!refund.getStatus().isWaiting()) {
            // A webhook or the safety net settled it while the provider was answering; both are authoritative.
            return;
        }
        lockPayment(tenant, refund);
        switch (answer.status()) {
            case SUCCEEDED -> {
                refund.markSucceeded(answer.providerRefundId(), answer.claimLink(), now);
                store.settlePending(tenant, refund.getPaymentId(), refund.getAmountCentavos(), now);
            }
            case PENDING -> refund.markPending(answer.providerRefundId(), answer.claimLink(),
                    now.plus(properties.initialBackoff()), now);
            case FAILED -> {
                refund.markFailed(PROVIDER_FAILED, now);
                store.releasePending(tenant, refund.getPaymentId(), refund.getAmountCentavos(), now);
            }
            case REQUESTED -> throw new IllegalStateException("A provider answer is never a request");
        }
        refunds.saveAndFlush(refund);
    }

    private void fail(TenantId tenant, UUID refundId, String failureCode, Instant now) {
        Refund refund = lockedRefund(tenant, refundId);
        if (!refund.getStatus().isWaiting()) {
            return;
        }
        lockPayment(tenant, refund);
        refund.markFailed(failureCode, now);
        store.releasePending(tenant, refund.getPaymentId(), refund.getAmountCentavos(), now);
        refunds.saveAndFlush(refund);
    }

    private Refund lockedRefund(TenantId tenant, UUID refundId) {
        return refunds.lockByRestaurantIdAndId(tenant.value(), refundId)
                .orElseThrow(() -> new IllegalStateException("A refund disappeared between its own transactions"));
    }

    /** Takes the payment's row lock, which the counter move below needs and which comes after the refund's. */
    private void lockPayment(TenantId tenant, Refund refund) {
        payments.lockByRestaurantIdAndId(tenant.value(), refund.getPaymentId())
                .orElseThrow(() -> new IllegalStateException("The payment a refund belongs to disappeared"));
    }

    private static String shortCode(String failureCode) {
        return failureCode == null || failureCode.length() <= FAILURE_CODE_MAX ? failureCode
                : failureCode.substring(0, FAILURE_CODE_MAX);
    }

    // ------------------------------------------------------------------------------------------ replays

    /**
     * A cancel whose caller key already named an act of this restaurant returns that act's order instead of
     * acting. The key lives on the action row and not on the refund, because three of a cancel's four shapes write
     * no refund row at all, and the replay has to work for them too.
     */
    private Optional<Disposition> replayedCancel(TenantId tenant, UUID orderId, UUID clientRequestId) {
        return orders.findActionByClientRequestId(tenant, clientRequestId).map(action -> {
            if (!action.orderId().equals(orderId)) {
                throw RefundRules.requestKeyReused();
            }
            Totals totals = refundQuery.totalsForOrder(tenant, orderId);
            return totals.refundableCentavos() > 0 ? Disposition.ACCEPTED : Disposition.DECIDED;
        });
    }

    /**
     * A refund whose caller key already named a refund of this order returns that refund, whichever operation
     * created it: the key identifies the act, not the endpoint. A key naming only an action row, or a row on
     * another order, is a reused key.
     */
    private Optional<UUID> replayedRefund(TenantId tenant, UUID orderId, UUID clientRequestId) {
        return orders.findActionByClientRequestId(tenant, clientRequestId).map(action -> {
            if (!action.orderId().equals(orderId) || action.refundId() == null) {
                throw RefundRules.requestKeyReused();
            }
            return action.refundId();
        });
    }

    private OrderRefundViews.Refund view(TenantId tenant, UUID orderId, UUID refundId) {
        List<OrderRefundViews.Refund> all = transaction.execute(status ->
                refundQuery.refundsForOrder(tenant, orderId));
        return Objects.requireNonNull(all, "refunds").stream()
                .filter(refund -> refund.id().equals(refundId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("A refund is missing from its own order"));
    }

    private static OrderAction action(RefundMode mode) {
        return switch (mode) {
            case FULL -> OrderAction.REFUND_FULL;
            case AMOUNT -> OrderAction.REFUND_AMOUNT;
            case LINES -> OrderAction.REFUND_LINES;
        };
    }

    // ------------------------------------------------------------------------------------------ shapes

    /** Which of a cancel's shapes this call is. */
    private sealed interface Plan {

        record Replayed(Disposition disposition) implements Plan {
        }

        /**
         * @param overrideGrantId the manager's grant that authorised the act, or null when the caller held the
         *        permission outright. It is decided here, with the shape, because which permission the act needs
         *        depends on that shape.
         */
        record Unpaid(UUID overrideGrantId) implements Plan {
        }

        record Paid(UUID overrideGrantId) implements Plan {
        }
    }

    /** What the money gates decided. */
    private sealed interface MoneyLeg {

        /** The money can be asked for, and this is what it comes to. */
        record Requestable(PricedRefund refund) implements MoneyLeg {
        }

        /** A money gate said no: the amount stays owed and visible on a cancelled order. */
        record Dropped(String problemCode, long owedCentavos) implements MoneyLeg {
        }

        /** There is no payment at all, so there is nothing to refund and nothing owed. */
        record None() implements MoneyLeg {
        }
    }

    /**
     * One refund's amount, its components, the remainder snapshot it wrote and the units it takes back.
     *
     * @param amountCentavos what the diner gets back in total: the food and drink part plus the service charge
     * @param serviceChargeCentavos the part of that amount which is service charge
     */
    private record PricedRefund(long amountCentavos, long grossCentavos, long merchantDiscountCentavos,
            long vatExemptCentavos, long statutoryDiscountCentavos, long serviceChargeCentavos,
            UUID resultingSnapshotId, List<RefundStore.RefundLine> lines) {
    }

    /** What transaction A committed, and what the provider must now be told. */
    private record Written(Disposition replay, MoneyLeg leg, UUID refundId, CreateRefundCommand providerCall) {

        static Written replayed(Disposition disposition) {
            return new Written(disposition, new MoneyLeg.None(), null, null);
        }

        static Written replayedRefund(UUID refundId) {
            return new Written(Disposition.REPLAYED, new MoneyLeg.None(), refundId, null);
        }

        static Written committed(MoneyLeg leg, Refund refund, CreateRefundCommand providerCall) {
            return new Written(null, leg, refund == null ? null : refund.getId(), providerCall);
        }
    }
}
