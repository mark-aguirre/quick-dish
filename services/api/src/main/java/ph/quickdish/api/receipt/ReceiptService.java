package ph.quickdish.api.receipt;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.ordering.PublicOrderService;
import ph.quickdish.api.ordering.PublicOrderService.AuthorizedOrder;
import ph.quickdish.api.payment.OrderPaymentQuery;
import ph.quickdish.api.payment.OrderPaymentQuery.PaidPayment;
import ph.quickdish.api.payment.SettlementLedger;
import ph.quickdish.api.receipt.ReceiptViews.PrintView;
import ph.quickdish.api.receipt.ReceiptViews.ReceiptView;
import ph.quickdish.api.receipt.ReceiptViews.StaffReceiptView;

/**
 * Reading a receipt, which is also what issues it. The first request for a paid order's receipt allocates its
 * number and writes the row; every later request returns that same row, from either side.
 *
 * <p>This class is deliberately <strong>not</strong> transactional. Two first reads of the same order race on the
 * one-receipt-per-order key, and the loser has to be able to re-read the winner's row: catching the conflict inside
 * a transaction would only hand the caller a rollback-only transaction and a 500. So the issue runs in its own
 * transaction ({@link ReceiptIssuer}), the conflict is caught out here, and the re-read is a fresh transaction.
 *
 * <p>Whether a receipt may exist at all is one question with one answer: the order's payment row says money
 * arrived. Order status is never consulted, because an abandoned checkout is driven to {@code CANCELLED} without a
 * payment and a status-based gate would issue a receipt, and consume a number, for a sale that never happened.
 */
@Service
public class ReceiptService {

    private static final Logger LOG = LoggerFactory.getLogger(ReceiptService.class);

    private final ReceiptRepository receipts;
    private final ReceiptIssuer issuer;
    private final ReceiptDocuments documents;
    private final ReceiptPrintRepository prints;
    private final ReceiptQuery query;
    private final OrderPaymentQuery payments;
    private final SettlementLedger ledger;
    private final PublicOrderService orders;
    private final QuickDishMetrics metrics;
    private final AuditTrail audit;
    private final Clock clock;

    ReceiptService(ReceiptRepository receipts, ReceiptIssuer issuer, ReceiptDocuments documents,
            ReceiptPrintRepository prints, ReceiptQuery query, OrderPaymentQuery payments,
            SettlementLedger ledger, PublicOrderService orders, QuickDishMetrics metrics, AuditTrail audit,
            Clock clock) {
        this.ledger = ledger;
        this.receipts = receipts;
        this.issuer = issuer;
        this.documents = documents;
        this.prints = prints;
        this.query = query;
        this.payments = payments;
        this.orders = orders;
        this.metrics = metrics;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * The receipt of the order this token belongs to. The pair (public id, token) is the only way in, exactly as it
     * is for order status.
     *
     * @throws ApiProblemException 404 for every way of not holding the order; 409 when it was never paid
     */
    public ReceiptView forDiner(String publicId, String token) {
        AuthorizedOrder order = orders.authorize(publicId, token)
                .orElseThrow(ReceiptProblems::notFound);
        TenantId tenant = order.tenantId();
        PaidPayment payment = paidPayment(tenant, order.orderId());
        return documents.render(tenant, receiptOf(tenant, order.orderId(), payment), payment);
    }

    /**
     * The receipt of one of the signed-in restaurant's orders, with its print trail.
     *
     * @throws ApiProblemException 404 when the order is unknown or belongs to another restaurant; 409 when it was
     *         never paid
     */
    @PreAuthorize("hasAuthority('PERM_RECEIPT_READ')")
    public StaffReceiptView forStaff(UUID orderId) {
        TenantId tenant = TenantContext.requireTenantId();
        requireOrder(tenant, orderId);
        PaidPayment payment = paidPayment(tenant, orderId);
        return documents.renderForStaff(tenant, receiptOf(tenant, orderId, payment), payment);
    }

    /**
     * Records that the restaurant printed this receipt, and says whether the copy is a reprint. A paid order whose
     * receipt was never read has it issued first, so this never answers 404 for an order that was paid.
     *
     * @throws ApiProblemException 404 when the order is unknown or belongs to another restaurant; 409 when it was
     *         never paid
     */
    @PreAuthorize("hasAuthority('PERM_RECEIPT_REPRINT')")
    @Transactional
    public PrintView recordPrint(UUID orderId) {
        TenantId tenant = TenantContext.requireTenantId();
        requireOrder(tenant, orderId);
        PaidPayment payment = paidPayment(tenant, orderId);
        return record(tenant, receiptOf(tenant, orderId, payment));
    }

    /**
     * Writes one print of one receipt, whether it is an order's or a share's. The trail is insert-only and the
     * mark is derived from it, so the second copy of either document reads as a reprint.
     */
    private PrintView record(TenantId tenant, Receipt receipt) {
        CurrentStaff staff = CurrentStaff.current();
        boolean reprint = documents.printed(tenant, receipt.getId());
        // The display name is denormalized onto the trail: it is the one render input of a receipt that can still
        // change, and a reprint has to state who made the original.
        // Truncated to what timestamptz keeps, so the time this call reports is the time the trail reports.
        ReceiptPrint print = prints.saveAndFlush(ReceiptPrint.record(tenant, receipt.getId(), staff.userId(),
                query.staffDisplayName(tenant, staff.userId()), reprint,
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        metrics.receiptPrinted();
        audit.record(AuditEvent.RECEIPT_REPRINTED, receipt.getId(), receipt.getReceiptNumber(),
                AuditDetails.of(AuditEvent.RECEIPT_REPRINTED)
                        .text("receiptNumber", receipt.getReceiptNumber())
                        .flag("reprint", reprint)
                        .build());
        LOG.info("Receipt print recorded receipt={} reprint={}", receipt.getId(), reprint);
        return PrintView.of(print);
    }

    /**
     * Records that the restaurant printed one share's receipt, and says whether the copy is a reprint. It closes
     * the gap an order's receipt has not had since {@code V28}: a share receipt is an ordinary receipt row, so a
     * print of it is recorded the same way, insert-only, with the second and later copies marked as reprints.
     *
     * @throws ApiProblemException 404 when this restaurant has no such share; 409 when it was never paid
     */
    @PreAuthorize("hasAuthority('PERM_RECEIPT_REPRINT')")
    @Transactional
    public PrintView recordSharePrint(UUID shareId) {
        TenantId tenant = TenantContext.requireTenantId();
        requireShare(tenant, shareId);
        PaidPayment payment = paidSharePayment(tenant, shareId);
        return record(tenant, receiptOfShare(tenant, shareId, payment));
    }

    /**
     * The number of one of this restaurant's receipts, or empty when the id names none. It issues nothing: the
     * printing paths ask it to prove a job names a document that exists, and a print queue must not allocate a
     * gap-free receipt number as a side effect.
     */
    public Optional<String> issuedReceiptNumber(TenantId tenant, UUID receiptId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(receiptId, "receiptId");
        return receipts.findByRestaurantIdAndId(tenant.value(), receiptId).map(Receipt::getReceiptNumber);
    }

    /**
     * The receipt of one paid share of a tab, for the diner holding the tab token. The caller has already proved
     * the token names the tab the share belongs to, so this takes the share directly.
     *
     * @throws ApiProblemException 404 when this restaurant has no such share; 409 when it was never paid
     */
    public ReceiptView forShare(TenantId tenant, UUID shareId) {
        requireShare(tenant, shareId);
        PaidPayment payment = paidSharePayment(tenant, shareId);
        return documents.renderShare(tenant, receiptOfShare(tenant, shareId, payment), payment);
    }

    /**
     * The staff copy of one paid share's receipt: the same document plus the claimant's name, so the restaurant
     * can hand a Senior or PWD claimant the invoice the law requires to name them, and the print trail.
     *
     * @throws ApiProblemException 404 when this restaurant has no such share; 409 when it was never paid
     */
    @PreAuthorize("hasAuthority('PERM_RECEIPT_READ')")
    public StaffReceiptView forStaffShare(UUID shareId) {
        TenantId tenant = TenantContext.requireTenantId();
        requireShare(tenant, shareId);
        PaidPayment payment = paidSharePayment(tenant, shareId);
        return documents.renderShareForStaff(tenant, receiptOfShare(tenant, shareId, payment), payment);
    }

    /**
     * The number of this order's receipt, or empty while it has none. Like the share form below it, it issues
     * nothing: the offline sync asks it to tell a bill that has already been receipted from one that has not, and
     * asking must not allocate a gap-free receipt number as a side effect.
     */
    public Optional<String> issuedOrderReceiptNumber(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return receipts.findByRestaurantIdAndOrderId(tenant.value(), orderId).map(Receipt::getReceiptNumber);
    }

    /**
     * The number of this share's receipt, or empty while it has none. It deliberately issues nothing: the staff
     * tab screen lists shares, and listing one must not allocate a gap-free receipt number as a side effect.
     */
    public Optional<String> issuedShareReceiptNumber(TenantId tenant, UUID shareId) {
        return receipts.findByRestaurantIdAndTabShareId(tenant.value(), shareId)
                .map(Receipt::getReceiptNumber);
    }

    /** Whether this share's own payment arrived, which is the one condition under which its receipt exists. */
    private PaidPayment paidSharePayment(TenantId tenant, UUID shareId) {
        requireSettled(ledger.findForShare(tenant, shareId));
        return payments.paidSharePayment(tenant, shareId).orElseThrow(() -> {
            LOG.debug("A receipt was asked for a share with no confirmed payment");
            return ReceiptProblems.notAvailable();
        });
    }

    /**
     * A bill paid in part has no receipt yet. Since a bill may be settled across several tenders, "money arrived"
     * is no longer the same question as "this sale is paid for": issuing on the first of three tenders would
     * freeze a document stating a total nobody has handed over yet, and consume a gap-free number doing it. A bill
     * that predates the ledger has no settlement row and keeps the original gate, which for it is the same answer.
     */
    private static void requireSettled(Optional<SettlementLedger.Balance> bill) {
        if (bill.isPresent() && !bill.get().settled()) {
            LOG.debug("A receipt was asked for a bill that is only part paid");
            throw ReceiptProblems.notAvailable();
        }
    }

    private void requireShare(TenantId tenant, UUID shareId) {
        if (!query.shareExists(tenant, shareId)) {
            LOG.debug("A receipt was asked for a share of another restaurant or none");
            throw ReceiptProblems.notFound();
        }
    }

    private Receipt receiptOfShare(TenantId tenant, UUID shareId, PaidPayment payment) {
        return receipts.findByRestaurantIdAndTabShareId(tenant.value(), shareId)
                .orElseGet(() -> issueShareOrReadBack(tenant, shareId, payment));
    }

    private Receipt issueShareOrReadBack(TenantId tenant, UUID shareId, PaidPayment payment) {
        try {
            return issuer.issueForShare(tenant, shareId, payment.method());
        } catch (DataIntegrityViolationException conflict) {
            metrics.receiptIssueConflict();
            LOG.info("A receipt was issued concurrently for the same share; reading the issued one share={}",
                    shareId);
            return receipts.findByRestaurantIdAndTabShareId(tenant.value(), shareId)
                    .orElseThrow(() -> new IllegalStateException(
                            "A receipt conflicted with one that cannot be read back for share " + shareId));
        }
    }

    /** Whether this order is paid, which is the one condition under which a receipt exists or can be issued. */
    private PaidPayment paidPayment(TenantId tenant, UUID orderId) {
        requireSettled(ledger.findForOrder(tenant, orderId));
        return payments.paidPayment(tenant, orderId).orElseThrow(() -> {
            LOG.debug("A receipt was asked for an order with no confirmed payment");
            return ReceiptProblems.notAvailable();
        });
    }

    private void requireOrder(TenantId tenant, UUID orderId) {
        if (!query.orderExists(tenant, orderId)) {
            LOG.debug("A receipt was asked for an order of another restaurant or none");
            throw ReceiptProblems.notFound();
        }
    }

    /**
     * The order's receipt, issued now when it has none. Two concurrent first reads both try to insert; the unique
     * key lets one through and the loser re-reads the winner's row. One retry only: a second failure means
     * something other than the race, and a 500 is the honest answer to it.
     */
    private Receipt receiptOf(TenantId tenant, UUID orderId, PaidPayment payment) {
        return receipts.findByRestaurantIdAndOrderId(tenant.value(), orderId)
                .orElseGet(() -> issueOrReadBack(tenant, orderId, payment));
    }

    private Receipt issueOrReadBack(TenantId tenant, UUID orderId, PaidPayment payment) {
        try {
            return issuer.issue(tenant, orderId, payment.method());
        } catch (DataIntegrityViolationException conflict) {
            metrics.receiptIssueConflict();
            LOG.info("A receipt was issued concurrently for the same order; reading the issued one order={}",
                    orderId);
            return receipts.findByRestaurantIdAndOrderId(tenant.value(), orderId)
                    .orElseThrow(() -> new IllegalStateException(
                            "A receipt conflicted with one that cannot be read back for order " + orderId));
        }
    }

}
