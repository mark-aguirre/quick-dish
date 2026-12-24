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
    private final SettlementLedger ledger;
    private final AuditTrail audit;
    private final TransactionTemplate transaction;
    private final Clock clock;

    CashPaymentService(PaymentStore store, PaymentRepository payments, PaymentExpiryService expiry,
            PayableOrderService orders, OrderPaymentRelease orderRelease, TabQuery tabs,
            TabPaymentRelease tabRelease, StatutoryDiscountService discounts,
            PromotionReservationService reservations, OpenShiftLookup openShifts, SettlementLedger ledger,
            AuditTrail audit, PlatformTransactionManager transactionManager, Clock clock) {
        this.ledger = ledger;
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
    /**
     * Takes part of one bill in cash, which is the same act {@link #collectForOrder} and {@link #collectForShare}
     * perform: an allocation of the whole remaining balance is an undivided sale, and that is what a command with
     * no stated amount asks for. Must be called without a transaction.
     *
     * @param kind which bill this settles, which is the only thing the two routes differ in
     * @throws ph.quickdish.api.common.web.ApiProblemException the refusals of the two routes, plus
     *         {@code 409 overpayment-refused} for an allocation above the remaining balance
     */
    @PreAuthorize("hasAuthority('PERM_PAYMENT_CASH_COLLECT')")
    public CashPayment addCashAllocation(SubjectKind kind, UUID subjectId, CashTenderCommand command) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(subjectId, "subjectId");
        Objects.requireNonNull(command, "command");
        if (kind == SubjectKind.ORDER) {
            return collectForOrder(subjectId, command);
        }
        UUID tabId = tabs.findShare(TenantContext.requireTenantId(), subjectId)
                .map(TabShareFacts::tabId)
                .orElseThrow(CashRules::notFound);
        return collectForShare(tabId, subjectId, command);
    }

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

    /** The one write of an order's tender: the payment, the allocation, the release and the audit row. */
    private CashPayment settleOrder(TenantId tenant, UUID orderId, CashTenderCommand command, UUID actor) {
        // The shipped freeze: idempotent, and the one place that refuses a claim still waiting for a decision.
        PayableOrder frozen = orders.freezeForPayment(tenant, orderId).orElseThrow(CashRules::notFound);
        requireAwaitingPayment(frozen.status());
        long amountDue = requirePositiveAmount(frozen.amountDueCentavos());
        Instant now = clock.instant();
        // The bill's own row, locked before the payment row, which keeps this product's one global lock order
        // intact. Everything below is decided against a balance that cannot move until this transaction commits.
        SettlementLedger.Balance bill = ledger.lockOrOpenForOrder(tenant, orderId, amountDue, now);
        requireExpectedBalance(bill.remainingCentavos(), command);
        long allocated = requireWithinBalance(command.allocatedCentavos(bill.remainingCentavos()), bill);
        long change = CashChange.of(allocated, command.tenderedCentavos());

        // The open drawer this money goes into, locked for the rest of this transaction: a tender that observed
        // the shift open has committed before the close, which takes the same row, can.
        ShiftRef shift = openShifts.requireOpenForTerminal(tenant, command.registerId());

        UUID paymentId = UUID.randomUUID();
        store.insertCashPayment(new PaymentStore.CashPayment(paymentId, tenant, orderId, null, null,
                frozen.calculationSnapshotId(), allocated, CURRENCY, command.tenderedCentavos(), change, actor,
                command.clientRequestId(), shift, now));
        SettlementLedger.Balance settled = ledger.addAllocation(tenant, bill.settlementId(), allocated, now);
        String subjectStatus = frozen.status().name();
        if (settled.settled()) {
            // The allocations have reached the amount due, so the whole bill is paid and the order is released
            // against that amount: the release compares the order's own total, never one tender's share of it.
            OrderPaymentRelease.Released released = orderRelease.release(tenant, orderId, frozen.orderNumber(),
                    settled.amountDueCentavos());
            if (released.result() != OrderPaymentRelease.Result.RELEASED) {
                // Nothing commits: the payment row above goes with it, so no money is recorded for an order that
                // was not released. Only a state that moved under the freeze lock can reach this.
                LOG.warn("Cash was not collected because the order could not be released result={}",
                        released.result());
                throw CashRules.notCollectable("This order could no longer be paid. Read it again.");
            }
            // The order is paid, so the capacity its promotions were holding is really spent. A share's holds were
            // redeemed when its round was placed, which is why only this path redeems.
            reservations.redeem(tenant, orderId, now);
            // The status the release left it in, not a fixed NEW: an order whose every line needs no kitchen
            // ticket is already COMPLETED when the counter's receipt is printed, and the receipt must say so.
            subjectStatus = released.status().name();
        } else {
            LOG.info("Part of a bill was taken in cash remainingCentavos={}", settled.remainingCentavos());
        }
        recordCollection(paymentId, frozen.orderNumber(), SubjectKind.ORDER, allocated,
                command.tenderedCentavos(), change, command.clientRequestId());
        return new CashPayment(paymentId, SubjectKind.ORDER, frozen.orderNumber(), null, allocated,
                command.tenderedCentavos(), change, now, subjectStatus, settled.settled(), false);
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
        Instant now = clock.instant();
        SettlementLedger.Balance bill = ledger.lockOrOpenForShare(tenant, shareId, amountDue, now);
        requireExpectedBalance(bill.remainingCentavos(), command);
        long allocated = requireWithinBalance(command.allocatedCentavos(bill.remainingCentavos()), bill);
        long change = CashChange.of(allocated, command.tenderedCentavos());

        ShiftRef shift = openShifts.requireOpenForTerminal(tenant, command.registerId());

        UUID paymentId = UUID.randomUUID();
        store.insertCashPayment(new PaymentStore.CashPayment(paymentId, tenant, null, tabId, shareId,
                share.calculationSnapshotId(), allocated, CURRENCY, command.tenderedCentavos(), change, actor,
                command.clientRequestId(), shift, now));
        SettlementLedger.Balance settled = ledger.addAllocation(tenant, bill.settlementId(), allocated, now);
        if (settled.settled()) {
            TabPaymentRelease.Result released = tabRelease.release(tenant, shareId, share.paymentReference(),
                    settled.amountDueCentavos());
            if (released != TabPaymentRelease.Result.RELEASED) {
                LOG.warn("Cash was not collected because the share could not be released result={}", released);
                throw CashRules.notCollectable("This share could no longer be paid. Read the bill again.");
            }
        } else {
            LOG.info("Part of a share was taken in cash remainingCentavos={}", settled.remainingCentavos());
        }
        recordCollection(paymentId, share.paymentReference(), SubjectKind.TAB_SHARE, allocated,
                command.tenderedCentavos(), change, command.clientRequestId());
        return new CashPayment(paymentId, SubjectKind.TAB_SHARE, null, share.paymentReference(), allocated,
                command.tenderedCentavos(), change, now, settled.settled() ? "PAID" : share.status().name(),
                settled.settled(), false);
    }

    // ------------------------------------------------------------------------------------------------ gates

    /**
     * Closes a live hosted checkout, so a subject a diner started paying for online can be settled at the counter
     * without any risk of being paid twice. A subject whose settleable payment is already {@code PAID} is refused
     * with no provider call at all.
     */
    private void closeAnyLiveCheckout(TenantId tenant, UUID subjectId, boolean share) {
        boolean settledInFull = (share ? ledger.findForShare(tenant, subjectId)
                : ledger.findForOrder(tenant, subjectId))
                .map(SettlementLedger.Balance::settled)
                // A bill that predates the ledger has no row, and for it a PAID payment is still the whole story:
                // nothing could have taken part of it, because partial tender did not exist when it was created.
                .orElseGet(() -> (share ? payments.findByRestaurantIdAndTabShareId(tenant.value(), subjectId)
                        : payments.findByRestaurantIdAndOrderId(tenant.value(), subjectId))
                        .filter(payment -> payment.getStatus() == PaymentStatus.PAID)
                        .isPresent());
        if (settledInFull) {
            LOG.info("Cash refused: this subject is already paid");
            throw CashRules.alreadySettled();
        }
        Optional<Payment> live = share
                ? payments.findLiveByRestaurantIdAndTabShareId(tenant.value(), subjectId)
                : payments.findLiveByRestaurantIdAndOrderId(tenant.value(), subjectId);
        if (live.isEmpty()) {
            return;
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

    /**
     * An allocation above what the bill still owes is refused here and unrepresentable in the database, so a bill
     * can never be settled twice however the request arrived.
     */
    private static long requireWithinBalance(long allocatedCentavos, SettlementLedger.Balance bill) {
        if (allocatedCentavos <= 0) {
            throw CashRules.notCollectable("There is nothing left to pay here.");
        }
        if (allocatedCentavos > bill.remainingCentavos()) {
            LOG.info("Cash refused: the tender is more than the bill still owes");
            throw CashRules.overpaymentRefused(bill.remainingCentavos());
        }
        return allocatedCentavos;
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

    /**
     * The figure the cashier was shown is the figure the tender is taken against, compared under the lock that
     * froze it. It is the bill's <em>remaining</em> balance, which on an undivided sale is its whole amount due:
     * a sale nobody has split sends and is compared against exactly the number it always was. On a bill another
     * tender or a refund moved under the screen, nothing is taken and the answer names the current figure.
     */
    private static void requireExpectedBalance(long remainingCentavos, CashTenderCommand command) {
        if (remainingCentavos != command.expectedAmountDueCentavos()) {
            LOG.info("Cash refused: the balance changed expectedCentavos={} remainingCentavos={}",
                    command.expectedAmountDueCentavos(), remainingCentavos);
            throw CashRules.amountChanged(remainingCentavos);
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
