package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.ordering.OrderPaymentRelease;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.ordering.PayableOrder;
import ph.quickdish.api.ordering.PayableOrderService;
import ph.quickdish.api.payment.CashPaymentViews.CashPayment;
import ph.quickdish.api.payment.CashPaymentViews.SubjectKind;
import ph.quickdish.api.payment.PaymentStore.CollectedCash;
import ph.quickdish.api.promotion.PromotionReservationService;
import ph.quickdish.api.shift.OpenShiftLookup;
import ph.quickdish.api.shift.ShiftRef;
import ph.quickdish.api.tab.TabPaymentRelease;
import ph.quickdish.api.tab.TabQuery;
import ph.quickdish.api.tab.TabShareFacts;

/**
 * Takes cash at the counter for one order or one share of a tab.
 *
 * <p>A cash payment is an ordinary {@code payments} row with {@code provider = 'CASH'}, written already
 * {@code PAID}: money that is in the drawer has no in-flight state to model, and every reader that asks "did money
 * arrive" answers yes for it with no cash branch of its own. The subject is then released through the same
 * {@link OrderPaymentRelease} and {@link TabPaymentRelease} a verified provider webhook releases it through, so
 * cash and card behave identically from that point on.
 *
 * <p>It runs <strong>outside</strong> a transaction, because step 2 may call the provider, and opens its own
 * around each write — the shape {@link PaymentExpiryService} already uses:
 * <ol>
 *   <li><strong>Replay.</strong> The request key is read first, so a double-tapped Confirm answers with the tender
 *       it already took instead of reaching the settleable unique index, which would read as "somebody else
 *       already took this money".</li>
 *   <li><strong>Read.</strong> The subject and its status; a subject that is not this restaurant's is a
 *       {@code 404}.</li>
 *   <li><strong>Close a live checkout.</strong> A diner's hosted session is expired at PayMongo first, and only a
 *       confirmed expiry continues, so the same subject can never be paid twice.</li>
 *   <li><strong>Settle.</strong> One transaction: freeze the calculation, compare the amount the cashier was
 *       shown with the stored one, compute the change, take the open drawer's row lock, insert the payment
 *       against that drawer, release the subject, redeem the promotion holds and record the act.</li>
 * </ol>
 *
 * <p>Cash moves only inside an open shift: without one this answers {@code 409 shift-not-open}, because cash with
 * no shift is cash nobody counted. The requirement is carried by the type the insert takes rather than checked
 * here, so no later cash path can forget it, and the drawer's row lock is held until this transaction commits, so
 * no tender can land after the count that was supposed to include it.
 *
 * <p>No receipt is issued or printed here. {@code ReceiptService} is already idempotent and race-safe for exactly
 * this reason, and a cash sale is not a different kind of sale: the console reads the receipt route once this
 * answers.
 */
@Service
public class CashPaymentService {

    private static final Logger LOG = LoggerFactory.getLogger(CashPaymentService.class);
    private static final String CURRENCY = "PHP";

    private final PaymentStore store;
    private final PaymentRepository payments;
    private final PaymentExpiryService expiry;
    private final PayableOrderService orders;
    private final OrderPaymentRelease orderRelease;
    private final TabQuery tabs;
    private final TabPaymentRelease tabRelease;
    private final StatutoryDiscountService discounts;
    private final PromotionReservationService reservations;
    private final OpenShiftLookup openShifts;
    private final AuditTrail audit;
    private final TransactionTemplate transaction;
    private final Clock clock;

    CashPaymentService(PaymentStore store, PaymentRepository payments, PaymentExpiryService expiry,
            PayableOrderService orders, OrderPaymentRelease orderRelease, TabQuery tabs,
            TabPaymentRelease tabRelease, StatutoryDiscountService discounts,
            PromotionReservationService reservations, OpenShiftLookup openShifts, AuditTrail audit,
            PlatformTransactionManager transactionManager, Clock clock) {
        this.store = store;
        this.payments = payments;
        this.expiry = expiry;
        this.orders = orders;
        this.orderRelease = orderRelease;
        this.tabs = tabs;
        this.tabRelease = tabRelease;
        this.discounts = discounts;
        this.reservations = reservations;
        this.openShifts = openShifts;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /**
     * Settles one order with money already in the drawer. Must be called without a transaction.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400 cash-tender-invalid} for a tender outside
     *         its bounds, {@code 404} for an order this restaurant does not have, {@code 409} for an order that
     *         cannot take cash, an amount that moved, a live session that could not be closed, a subject that is
     *         already paid, or a request key already used for another tender
     */
    @PreAuthorize("hasAuthority('PERM_PAYMENT_CASH_COLLECT')")
    public CashPayment collectForOrder(UUID orderId, CashTenderCommand command) {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();

        Optional<CollectedCash> replay = store.findCashPaymentByRequestKey(tenant, command.clientRequestId());
        if (replay.isPresent()) {
            return replayedOrder(tenant, orderId, replay.get());
        }
        PayableOrder order = orders.find(tenant, orderId).orElseThrow(CashRules::notFound);
        requireAwaitingPayment(order.status());
        closeAnyLiveCheckout(tenant, orderId, false);

        CashPayment collected = transaction.execute(status -> settleOrder(tenant, orderId, command, actor));
        return Objects.requireNonNull(collected, "collected");
    }

    /**
     * Settles one share of a tab with money already in the drawer. Must be called without a transaction.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException the order route's refusals, with the share's own
     *         states behind {@code cash-not-collectable}: a {@code PAID} or {@code VOID} share takes no cash
     */
    @PreAuthorize("hasAuthority('PERM_PAYMENT_CASH_COLLECT')")
    public CashPayment collectForShare(UUID tabId, UUID shareId, CashTenderCommand command) {
        Objects.requireNonNull(tabId, "tabId");
        Objects.requireNonNull(shareId, "shareId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();

        Optional<CollectedCash> replay = store.findCashPaymentByRequestKey(tenant, command.clientRequestId());
        if (replay.isPresent()) {
            return replayedShare(tenant, shareId, replay.get());
        }
        TabShareFacts share = requireShare(tenant, tabId, shareId);
        if (!share.status().isPayable()) {
            LOG.info("Cash refused: the share is {}", share.status());
            throw CashRules.notCollectable("This share is " + share.status()
                    + ", so no cash can be taken for it.");
        }
        requireShareClaimDecided(tenant, shareId, share);
        closeAnyLiveCheckout(tenant, shareId, true);

        CashPayment collected = transaction.execute(status -> settleShare(tenant, tabId, shareId, command, actor));
        return Objects.requireNonNull(collected, "collected");
    }

    // --------------------------------------------------------------------------------------------- settling

    /** The one write of an order's tender: the payment, the release, the redemptions and the audit row. */
    private CashPayment settleOrder(TenantId tenant, UUID orderId, CashTenderCommand command, UUID actor) {
        // The shipped freeze: idempotent, and the one place that refuses a claim still waiting for a decision.
        PayableOrder frozen = orders.freezeForPayment(tenant, orderId).orElseThrow(CashRules::notFound);
        requireAwaitingPayment(frozen.status());
        long amountDue = requirePositiveAmount(frozen.amountDueCentavos());
        requireExpectedAmount(amountDue, command);
        long change = CashChange.of(amountDue, command.tenderedCentavos());

        // The open drawer this money goes into, locked for the rest of this transaction: a tender that observed
        // the shift open has committed before the close, which takes the same row, can.
        ShiftRef shift = openShifts.requireOpen(tenant);

        Instant now = clock.instant();
        UUID paymentId = UUID.randomUUID();
        store.insertCashPayment(new PaymentStore.CashPayment(paymentId, tenant, orderId, null, null,
                frozen.calculationSnapshotId(), amountDue, CURRENCY, command.tenderedCentavos(), change, actor,
                command.clientRequestId(), shift, now));
        OrderPaymentRelease.Released released = orderRelease.release(tenant, orderId, frozen.orderNumber(),
                amountDue);
        if (released.result() != OrderPaymentRelease.Result.RELEASED) {
            // Nothing commits: the payment row above goes with it, so no money is recorded for an order that was
            // not released. Only a state that moved under the freeze lock can reach this.
            LOG.warn("Cash was not collected because the order could not be released result={}",
                    released.result());
            throw CashRules.notCollectable("This order could no longer be paid. Read it again.");
        }
        // The order is paid, so the capacity its promotions were holding is really spent. A share's holds were
        // redeemed when its round was placed, which is why only this path redeems.
        reservations.redeem(tenant, orderId, now);
        recordCollection(paymentId, frozen.orderNumber(), SubjectKind.ORDER, amountDue,
                command.tenderedCentavos(), change, command.clientRequestId());
        // The status the release left it in, not a fixed NEW: an order whose every line needs no kitchen ticket
        // is already COMPLETED when the counter's receipt is printed, and the receipt must say so.
        return new CashPayment(paymentId, SubjectKind.ORDER, frozen.orderNumber(), null, amountDue,
                command.tenderedCentavos(), change, now, released.status().name(), true, false);
    }

    /** The same write for a share. The amount due is its frozen calculation's; a share has no freeze step. */
    private CashPayment settleShare(TenantId tenant, UUID tabId, UUID shareId, CashTenderCommand command,
            UUID actor) {
        TabShareFacts share = requireShare(tenant, tabId, shareId);
        if (!share.status().isPayable()) {
            throw CashRules.notCollectable("This share is " + share.status()
                    + ", so no cash can be taken for it.");
        }
        if (share.calculationSnapshotId() == null) {
            throw new IllegalStateException("A planned share has no calculation to charge");
        }
        requireShareClaimDecided(tenant, shareId, share);
        long amountDue = requirePositiveAmount(share.amountDueCentavos());
        requireExpectedAmount(amountDue, command);
        long change = CashChange.of(amountDue, command.tenderedCentavos());

        ShiftRef shift = openShifts.requireOpen(tenant);

        Instant now = clock.instant();
        UUID paymentId = UUID.randomUUID();
        store.insertCashPayment(new PaymentStore.CashPayment(paymentId, tenant, null, tabId, shareId,
                share.calculationSnapshotId(), amountDue, CURRENCY, command.tenderedCentavos(), change, actor,
                command.clientRequestId(), shift, now));
        TabPaymentRelease.Result released = tabRelease.release(tenant, shareId, share.paymentReference(),
                amountDue);
        if (released != TabPaymentRelease.Result.RELEASED) {
            LOG.warn("Cash was not collected because the share could not be released result={}", released);
            throw CashRules.notCollectable("This share could no longer be paid. Read the bill again.");
        }
        recordCollection(paymentId, share.paymentReference(), SubjectKind.TAB_SHARE, amountDue,
                command.tenderedCentavos(), change, command.clientRequestId());
        return new CashPayment(paymentId, SubjectKind.TAB_SHARE, null, share.paymentReference(), amountDue,
                command.tenderedCentavos(), change, now, "PAID", true, false);
    }

    // ------------------------------------------------------------------------------------------------ gates

    /**
     * Closes a live hosted checkout, so a subject a diner started paying for online can be settled at the counter
     * without any risk of being paid twice. A subject whose settleable payment is already {@code PAID} is refused
     * with no provider call at all.
     */
    private void closeAnyLiveCheckout(TenantId tenant, UUID subjectId, boolean share) {
        Optional<Payment> settleable = share
                ? payments.findByRestaurantIdAndTabShareId(tenant.value(), subjectId)
                : payments.findByRestaurantIdAndOrderId(tenant.value(), subjectId);
        if (settleable.isEmpty()) {
            return;
        }
        PaymentStatus status = settleable.get().getStatus();
        if (status == PaymentStatus.PAID) {
            LOG.info("Cash refused: this subject is already paid");
            throw CashRules.alreadySettled();
        }
        PaymentExpiryService.Outcome outcome = share
                ? expiry.closeShareForCounterSettlement(tenant, subjectId)
                : expiry.closeForCounterSettlement(tenant, subjectId);
        switch (outcome) {
            case CLOSED -> LOG.info("A live checkout was closed so cash could be taken at the counter");
            case PAID -> throw CashRules.alreadySettled();
            case ONGOING -> throw CashRules.paymentInProgress();
        }
    }

    private static void requireAwaitingPayment(OrderStatus status) {
        if (status != OrderStatus.AWAITING_PAYMENT) {
            // A PAYMENT_FAILED order is never revived: its stock and promotion capacity have already gone back,
            // so the cashier enters the order again instead.
            LOG.info("Cash refused: the order is {}", status);
            throw CashRules.notCollectable("This order is " + status + ", so no cash can be taken for it.");
        }
    }

    /**
     * A share's own pending-claim gate, which is the read the share checkout path performs and the gate
     * {@code freezeForPayment} stands for on the order side: the amount would move after the money was counted.
     */
    private void requireShareClaimDecided(TenantId tenant, UUID shareId, TabShareFacts share) {
        if (share.claimId() == null) {
            return;
        }
        boolean pending = discounts.findForShare(tenant, shareId)
                .filter(claim -> claim.status() == StatutoryClaimStatus.PENDING)
                .isPresent();
        if (pending) {
            throw CashRules.notCollectable("The statutory discount claim is still waiting for verification.");
        }
    }

    private static long requirePositiveAmount(long amountDueCentavos) {
        if (amountDueCentavos <= 0) {
            // A subject that owes nothing is released with no payment at all, by the zero-pay path.
            throw CashRules.notCollectable("There is nothing to pay here.");
        }
        return amountDueCentavos;
    }

    /** The amount the cashier was shown is the amount taken, compared under the lock that froze it. */
    private static void requireExpectedAmount(long amountDue, CashTenderCommand command) {
        if (amountDue != command.expectedAmountDueCentavos()) {
            LOG.info("Cash refused: the amount changed expectedCentavos={} amountDueCentavos={}",
                    command.expectedAmountDueCentavos(), amountDue);
            throw CashRules.amountChanged(amountDue);
        }
    }

    private TabShareFacts requireShare(TenantId tenant, UUID tabId, UUID shareId) {
        return tabs.findShare(tenant, shareId)
                .filter(share -> share.tabId().equals(tabId))
                .orElseThrow(CashRules::notFound);
    }

    // ----------------------------------------------------------------------------------------------- replay

    /** A repeat of the same key answers with the tender it already took, and takes nothing. */
    private CashPayment replayedOrder(TenantId tenant, UUID orderId, CollectedCash cash) {
        if (!orderId.equals(cash.orderId())) {
            LOG.info("Cash refused: the request key already settled another subject");
            throw CashRules.requestKeyReused();
        }
        PayableOrder order = orders.find(tenant, orderId).orElseThrow(CashRules::notFound);
        LOG.debug("Cash tender replayed orderNumber={}", order.orderNumber());
        return new CashPayment(cash.paymentId(), SubjectKind.ORDER, order.orderNumber(), null,
                cash.amountCentavos(), cash.tenderedCentavos(), cash.changeCentavos(), cash.paidAt(),
                order.status().name(), true, true);
    }

    private CashPayment replayedShare(TenantId tenant, UUID shareId, CollectedCash cash) {
        if (!shareId.equals(cash.shareId())) {
            LOG.info("Cash refused: the request key already settled another subject");
            throw CashRules.requestKeyReused();
        }
        TabShareFacts share = tabs.findShare(tenant, shareId).orElseThrow(CashRules::notFound);
        LOG.debug("Cash tender replayed paymentReference={}", share.paymentReference());
        return new CashPayment(cash.paymentId(), SubjectKind.TAB_SHARE, null, share.paymentReference(),
                cash.amountCentavos(), cash.tenderedCentavos(), cash.changeCentavos(), cash.paidAt(),
                share.status().name(), true, true);
    }

    /**
     * Records the act in the same transaction as the money, naming the amounts and what was settled.
     * {@code COUNTER_PAYMENT_RECORDED} is deliberately not emitted beside it: that name is reserved for a tender
     * recorded at the counter that QuickDish did not verify, and cash is verified, because the cashier is holding
     * it.
     */
    private void recordCollection(UUID paymentId, String subjectLabel, SubjectKind kind, long amountCentavos,
            long tenderedCentavos, long changeCentavos, UUID clientRequestId) {
        audit.record(AuditEvent.CASH_PAYMENT_COLLECTED, paymentId, subjectLabel,
                AuditDetails.of(AuditEvent.CASH_PAYMENT_COLLECTED)
                        .centavos("amountCentavos", amountCentavos)
                        .centavos("tenderedCentavos", tenderedCentavos)
                        .centavos("changeCentavos", changeCentavos)
                        .text("subjectKind", kind.name())
                        .build(),
                clientRequestId, null);
    }
}
