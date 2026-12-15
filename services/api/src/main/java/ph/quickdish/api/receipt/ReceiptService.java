package ph.quickdish.api.receipt;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.ordering.PublicOrderService;
import ph.quickdish.api.ordering.PublicOrderService.AuthorizedOrder;
import ph.quickdish.api.payment.OrderPaymentQuery;
import ph.quickdish.api.payment.OrderPaymentQuery.PaidPayment;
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
    private final PublicOrderService orders;
    private final QuickDishMetrics metrics;
    private final Clock clock;

    ReceiptService(ReceiptRepository receipts, ReceiptIssuer issuer, ReceiptDocuments documents,
            ReceiptPrintRepository prints, ReceiptQuery query, OrderPaymentQuery payments,
            PublicOrderService orders, QuickDishMetrics metrics, Clock clock) {
        this.receipts = receipts;
        this.issuer = issuer;
        this.documents = documents;
        this.prints = prints;
        this.query = query;
        this.payments = payments;
        this.orders = orders;
        this.metrics = metrics;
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
    public PrintView recordPrint(UUID orderId) {
        TenantId tenant = TenantContext.requireTenantId();
        requireOrder(tenant, orderId);
        PaidPayment payment = paidPayment(tenant, orderId);
        Receipt receipt = receiptOf(tenant, orderId, payment);
        CurrentStaff staff = CurrentStaff.current();
        boolean reprint = documents.printed(tenant, receipt.getId());
        // The display name is denormalized onto the trail: it is the one render input of a receipt that can still
        // change, and a reprint has to state who made the original.
        // Truncated to what timestamptz keeps, so the time this call reports is the time the trail reports.
        ReceiptPrint print = prints.saveAndFlush(ReceiptPrint.record(tenant, receipt.getId(), staff.userId(),
                query.staffDisplayName(tenant, staff.userId()), reprint,
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        metrics.receiptPrinted();
        LOG.info("Receipt print recorded order={} reprint={}", orderId, reprint);
        return PrintView.of(print);
    }

    /** Whether this order is paid, which is the one condition under which a receipt exists or can be issued. */
    private PaidPayment paidPayment(TenantId tenant, UUID orderId) {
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
