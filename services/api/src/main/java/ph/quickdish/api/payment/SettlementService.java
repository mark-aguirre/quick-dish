package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.ordering.PayableOrder;
import ph.quickdish.api.ordering.PayableOrderService;
import ph.quickdish.api.payment.CashPaymentViews.CashPayment;
import ph.quickdish.api.payment.CashPaymentViews.SubjectKind;
import ph.quickdish.api.payment.PaymentCheckoutService.AllocationCheckout;
import ph.quickdish.api.payment.PaymentCheckoutService.AllocationSubject;
import ph.quickdish.api.payment.SettlementViews.CashAllocationView;
import ph.quickdish.api.payment.SettlementViews.OnlineAllocationStart;
import ph.quickdish.api.payment.SettlementViews.PaymentAllocation;
import ph.quickdish.api.payment.SettlementViews.SubjectPath;
import ph.quickdish.api.payment.SettlementViews.SubjectSettlementView;
import ph.quickdish.api.payment.StaffPaymentViews.CashCollector;
import ph.quickdish.api.tab.TabQuery;
import ph.quickdish.api.tab.TabShareFacts;

/**
 * Settling one bill across several tenders. A bill is an order or one share of a tab, and it may be paid with any
 * number of tenders as long as they add up to what it owes and never to more: PHP 500 in cash plus PHP 300 on a
 * card is two {@code payments} rows against one subject, each its own allocation.
 *
 * <p>Three acts, and no fourth. Reading the bill answers the server's own remaining balance, which is the number
 * the split-tender screen draws. A cash allocation is {@link CashPaymentService}'s existing tender with an amount
 * on it, so the open-shift requirement, the live-checkout close, the change arithmetic and the audit row are the
 * ones already shipped. An online allocation is an ordinary hosted checkout for the allocated amount through the
 * shipped {@link PaymentCheckoutService}: no new provider endpoint, request field or status reading, and the bill
 * stays unsettled until that allocation's verified webhook arrives.
 *
 * <p>Overpayment is refused by {@link SettlementLedger} and made unrepresentable by the database, so a bill can
 * never be settled for more than it owes however the request arrived.
 *
 * <p>Like every other path that may call the provider it runs <strong>outside</strong> a transaction and opens its
 * own around each write.
 */
@Service
public class SettlementService {

    private static final Logger LOG = LoggerFactory.getLogger(SettlementService.class);

    private final SettlementLedger ledger;
    private final AllocationQuery allocations;
    private final CashPaymentService cash;
    private final PaymentCheckoutService checkouts;
    private final PayableOrderService orders;
    private final TabQuery tabs;
    private final StatutoryDiscountService discounts;
    private final TransactionTemplate transaction;
    private final Clock clock;

    SettlementService(SettlementLedger ledger, AllocationQuery allocations, CashPaymentService cash,
            PaymentCheckoutService checkouts, PayableOrderService orders, TabQuery tabs,
            StatutoryDiscountService discounts, PlatformTransactionManager transactionManager, Clock clock) {
        this.ledger = ledger;
        this.allocations = allocations;
        this.cash = cash;
        this.checkouts = checkouts;
        this.orders = orders;
        this.tabs = tabs;
        this.discounts = discounts;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /**
     * What this bill owes, what has been tendered against it and every tender that got it there.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} for a subject this restaurant does not
     *         have
     */
    @PreAuthorize("hasAuthority('PERM_PAYMENT_READ')")
    // The bill, its tenders and the subject behind them are read in one transaction, which the collaborators
    // require rather than open: the subject lookup and the allocation query are both MANDATORY, so a read with no
    // transaction of its own fails outright. It is read-only, which is also what makes the three figures agree
    // with each other rather than with three different moments.
    @Transactional(readOnly = true)
    public SubjectSettlementView read(SubjectPath path, UUID subjectId) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(subjectId, "subjectId");
        return settlementOf(TenantContext.requireTenantId(), subject(path, subjectId));
    }

    /**
     * Takes part of this bill in cash. An amount of null settles the whole remaining balance, which is what an
     * undivided sale always asks for and why nothing about one changes.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409 overpayment-refused} above the remaining
     *         balance, {@code 409 cash-amount-changed} when the balance moved under the screen, and every refusal
     *         a whole-bill cash tender already raises
     */
    @PreAuthorize("hasAuthority('PERM_PAYMENT_CASH_COLLECT')")
    // The tender and the balance it leaves are one answer, so they are read in the transaction that took the
    // money rather than in one opened after it: the subject lookup and the allocation query are MANDATORY, and a
    // balance read outside the write could state a figure a concurrent tender had already moved.
    @Transactional
    public Collected addCash(SubjectPath path, UUID subjectId, CashTenderCommand command) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(subjectId, "subjectId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        Subject subject = subject(path, subjectId);
        CashPayment collected = cash.addCashAllocation(path.kind(), subjectId, command);
        return new Collected(new CashAllocationView(allocationOf(tenant, subject, collected.paymentId()),
                settlementOf(tenant, subject)), collected.replayed());
    }

    /** A cash allocation and whether this request took it or replayed one it had already taken. */
    public record Collected(CashAllocationView view, boolean replayed) {
    }

    /**
     * Opens a hosted checkout for part of this bill. Must be called without a transaction, because it calls the
     * provider.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409 payment-in-progress} when a live checkout
     *         for this bill is already open, which a subject may hold only one of, {@code 409 overpayment-refused}
     *         above the remaining balance, {@code 409 cash-amount-changed} when the balance moved
     */
    @PreAuthorize("hasAuthority('PERM_PAYMENT_CASH_COLLECT')")
    public Started startOnline(SubjectPath path, UUID subjectId, OnlineAllocationCommand command) {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(subjectId, "subjectId");
        Objects.requireNonNull(command, "command");
        TenantId tenant = TenantContext.requireTenantId();
        Subject subject = subject(path, subjectId);

        Optional<AllocationQuery.Started> replay = allocations.byRequestKey(tenant, command.clientRequestId());
        if (replay.isPresent()) {
            return new Started(replayed(tenant, subject, replay.get()), true);
        }
        requirePayable(tenant, subject);

        // One short transaction to size the allocation against a balance that cannot move while it is held. The
        // provider is called after it commits, which is the shape every other provider path in this product uses.
        long allocated = Objects.requireNonNull(transaction.execute(status -> {
            Instant now = clock.instant();
            SettlementLedger.Balance bill = subject.orderId() != null
                    ? ledger.lockOrOpenForOrder(tenant, subject.orderId(), subject.amountDueCentavos(), now)
                    : ledger.lockOrOpenForShare(tenant, subject.shareId(), subject.amountDueCentavos(), now);
            if (bill.remainingCentavos() != command.expectedRemainingCentavos()) {
                throw CashRules.amountChanged(bill.remainingCentavos());
            }
            long amount = command.amountCentavos() == null ? bill.remainingCentavos() : command.amountCentavos();
            if (amount <= 0) {
                throw CashRules.notCollectable("There is nothing left to pay here.");
            }
            if (amount > bill.remainingCentavos()) {
                throw CashRules.overpaymentRefused(bill.remainingCentavos());
            }
            return amount;
        }), "allocated");

        AllocationCheckout checkout = checkouts.startAllocation(new AllocationSubject(tenant, subject.orderId(),
                subject.tabId(), subject.shareId(), subject.calculationSnapshotId(), subject.publicId(),
                subject.label()), allocated, command.clientRequestId(), subject.providerLineName());
        LOG.info("An online allocation was opened amountCentavos={}", allocated);
        return new Started(new OnlineAllocationStart(checkout.paymentId(), checkout.amountCentavos(),
                checkout.checkoutUrl(), checkout.expiresAt(), settlementOf(tenant, subject)), false);
    }

    /** An opened hosted checkout and whether this request opened it or replayed one it had already opened. */
    public record Started(OnlineAllocationStart view, boolean replayed) {
    }

    /**
     * Part of a bill to be paid online. It names no provider field of any kind.
     *
     * @param amountCentavos how much of the bill to collect online, or null for the whole remaining balance
     * @param expectedRemainingCentavos the balance the screen showed; a balance that moved collects nothing
     */
    public record OnlineAllocationCommand(UUID clientRequestId, Long amountCentavos,
            long expectedRemainingCentavos) {

        public OnlineAllocationCommand {
            Objects.requireNonNull(clientRequestId, "clientRequestId");
            if (expectedRemainingCentavos < 0) {
                throw CashRules.tenderInvalid("expectedRemainingCentavos must be 0 or more.");
            }
            if (amountCentavos != null
                    && (amountCentavos < 1 || amountCentavos > CashTenderCommand.MAX_TENDER_CENTAVOS)) {
                throw CashRules.tenderInvalid("amountCentavos must be between 1 and "
                        + CashTenderCommand.MAX_TENDER_CENTAVOS + ".");
            }
        }
    }

    // ------------------------------------------------------------------------------------------- the subject

    /**
     * One bill, read from whichever feature owns it.
     *
     * @param providerLineName what a hosted page shows the customer: the bill, never the dishes
     */
    private record Subject(SubjectKind kind, UUID orderId, UUID tabId, UUID shareId, UUID calculationSnapshotId,
            UUID publicId, String label, long amountDueCentavos, String providerLineName) {
    }

    private Subject subject(SubjectPath path, UUID subjectId) {
        TenantId tenant = TenantContext.requireTenantId();
        if (path == SubjectPath.ORDERS) {
            PayableOrder order = orders.find(tenant, subjectId).orElseThrow(CashRules::notFound);
            return new Subject(SubjectKind.ORDER, order.orderId(), null, null, order.calculationSnapshotId(),
                    order.publicId(), order.orderNumber(), order.amountDueCentavos(),
                    "Order " + order.orderNumber());
        }
        TabShareFacts share = tabs.findShare(tenant, subjectId).orElseThrow(CashRules::notFound);
        return new Subject(SubjectKind.TAB_SHARE, null, share.tabId(), share.shareId(),
                share.calculationSnapshotId(), share.shareId(), share.paymentReference(),
                share.amountDueCentavos(), share.providerLineName());
    }

    /**
     * The gates an online allocation has to pass before the provider is reached, which are the gates a whole-bill
     * checkout already applies: the subject must still be payable and a claim must already be decided, because the
     * amount would otherwise move after the customer has been charged.
     */
    private void requirePayable(TenantId tenant, Subject subject) {
        if (subject.calculationSnapshotId() == null) {
            throw new IllegalStateException("A subject with no frozen calculation has nothing to charge");
        }
        if (subject.kind() == SubjectKind.ORDER) {
            PayableOrder order = orders.find(tenant, subject.orderId()).orElseThrow(CashRules::notFound);
            if (order.status() != OrderStatus.AWAITING_PAYMENT) {
                throw CashRules.notCollectable("This order is " + order.status()
                        + ", so no money can be taken for it.");
            }
            if (awaitingVerification(discounts.findForOrder(tenant, subject.orderId()))) {
                throw CashRules.notCollectable("The statutory discount claim is still waiting for verification.");
            }
            return;
        }
        TabShareFacts share = tabs.findShare(tenant, subject.shareId()).orElseThrow(CashRules::notFound);
        if (!share.status().isPayable()) {
            throw CashRules.notCollectable("This share is " + share.status()
                    + ", so no money can be taken for it.");
        }
        if (share.claimId() != null && awaitingVerification(discounts.findForShare(tenant, subject.shareId()))) {
            throw CashRules.notCollectable("The statutory discount claim is still waiting for verification.");
        }
    }

    private static boolean awaitingVerification(Optional<StatutoryDiscountService.ClaimView> claim) {
        return claim.filter(found -> found.status() == StatutoryClaimStatus.PENDING).isPresent();
    }

    // --------------------------------------------------------------------------------------------- the views

    private SubjectSettlementView settlementOf(TenantId tenant, Subject subject) {
        List<PaymentAllocation> tenders = tenders(tenant, subject);
        Optional<SettlementLedger.Balance> bill = subject.orderId() != null
                ? ledger.findForOrder(tenant, subject.orderId())
                : ledger.findForShare(tenant, subject.shareId());
        if (bill.isPresent()) {
            SettlementLedger.Balance balance = bill.get();
            return new SubjectSettlementView(subject.kind(), subjectIdOf(subject), subject.label(),
                    balance.amountDueCentavos(), balance.settledCentavos(), balance.remainingCentavos(),
                    balance.settled() ? SettlementStatus.SETTLED : SettlementStatus.OPEN, tenders);
        }
        // A bill that predates the ledger has no row: V42 built the table empty. Its settled amount is the sum of
        // the tenders it does have, which under the one-payment rule it was created with is at most one of them.
        long settled = tenders.stream()
                .filter(tender -> tender.status() == PaymentStatus.PAID)
                .mapToLong(PaymentAllocation::amountCentavos)
                .sum();
        long amountDue = subject.amountDueCentavos();
        return new SubjectSettlementView(subject.kind(), subjectIdOf(subject), subject.label(), amountDue, settled,
                Math.max(amountDue - settled, 0),
                settled >= amountDue ? SettlementStatus.SETTLED : SettlementStatus.OPEN, tenders);
    }

    private List<PaymentAllocation> tenders(TenantId tenant, Subject subject) {
        List<AllocationQuery.Tender> rows = subject.orderId() != null
                ? allocations.forOrder(tenant, subject.orderId())
                : allocations.forShare(tenant, subject.shareId());
        return rows.stream().map(SettlementService::allocation).toList();
    }

    private PaymentAllocation allocationOf(TenantId tenant, Subject subject, UUID paymentId) {
        return tenders(tenant, subject).stream()
                .filter(tender -> tender.paymentId().equals(paymentId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("A tender just taken could not be read back"));
    }

    private static PaymentAllocation allocation(AllocationQuery.Tender tender) {
        return new PaymentAllocation(tender.paymentId(), tender.status(), tender.method(),
                tender.amountCentavos(), tender.tenderedCentavos(), tender.changeCentavos(),
                tender.collectedBy() == null ? null
                        : new CashCollector(tender.collectedBy(), tender.collectedByName()),
                tender.createdAt(), tender.paidAt());
    }

    /** A repeat of the same request key answers with the session it already opened, and opens nothing. */
    private OnlineAllocationStart replayed(TenantId tenant, Subject subject, AllocationQuery.Started started) {
        UUID named = started.orderId() != null ? started.orderId() : started.tabShareId();
        if (!subjectIdOf(subject).equals(named)) {
            LOG.info("An allocation was refused: the request key already started another bill's");
            throw CashRules.requestKeyReused();
        }
        if (started.checkoutUrl() == null) {
            // The key belongs to a tender that reached no hosted page at all, which a cash allocation is.
            throw CashRules.requestKeyReused();
        }
        return new OnlineAllocationStart(started.paymentId(), started.amountCentavos(), started.checkoutUrl(),
                started.checkoutExpiresAt(), settlementOf(tenant, subject));
    }

    private static UUID subjectIdOf(Subject subject) {
        return subject.orderId() != null ? subject.orderId() : subject.shareId();
    }
}
