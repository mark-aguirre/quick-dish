package ph.quickdish.api.receipt;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.receipt.ReceiptQuery.ChargedOrder;
import ph.quickdish.api.receipt.ReceiptQuery.SoldLine;
import ph.quickdish.api.tenant.RestaurantDirectory;
import ph.quickdish.api.tenant.RestaurantDirectory.LegalIdentity;
import ph.quickdish.api.tenant.TaxSettings;

/**
 * Issues one receipt: it computes the amount block from the frozen rows, takes the restaurant's next number and
 * inserts the row, and does nothing else.
 *
 * <p>It runs in a transaction of its own ({@link Propagation#REQUIRES_NEW}) so that the caller can recover from the
 * race two first reads of the same order produce: the unique key lets exactly one insert through, and the loser's
 * transaction — its counter increment included — rolls back here, leaving the caller free to re-read the winner's
 * row rather than receiving a 500. Allocating inside the caller's transaction instead would mark that transaction
 * rollback-only and make the recovery impossible.
 */
@Service
class ReceiptIssuer {

    /**
     * The five methods a receipt may name, which is also what the database accepts in that column: the four rails
     * a provider confirms, and cash taken at the counter.
     */
    private static final Set<String> METHODS = Set.of("card", "gcash", "paymaya", "qrph", "cash");

    private static final Logger LOG = LoggerFactory.getLogger(ReceiptIssuer.class);

    private final ReceiptQuery query;
    private final ReceiptRepository receipts;
    private final ReceiptNumbers numbers;
    private final RestaurantDirectory restaurants;
    private final QuickDishMetrics metrics;
    private final Clock clock;

    ReceiptIssuer(ReceiptQuery query, ReceiptRepository receipts, ReceiptNumbers numbers,
            RestaurantDirectory restaurants, QuickDishMetrics metrics, Clock clock) {
        this.query = query;
        this.receipts = receipts;
        this.numbers = numbers;
        this.restaurants = restaurants;
        this.metrics = metrics;
        this.clock = clock;
    }

    /**
     * Allocates the number and writes the row. The caller has already established that the order was paid.
     *
     * @param paymentMethod the method the paid event named, or null when it named none
     * @throws ph.quickdish.api.common.web.ApiProblemException 409 {@code receipt-not-available} when the order
     *         carries no frozen charge snapshot, which only a pre-snapshot historical order does
     * @throws org.springframework.dao.DataIntegrityViolationException when another request issued this order's
     *         receipt first, which the caller recovers from by re-reading it
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Receipt issue(TenantId tenant, UUID orderId, String paymentMethod) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        ChargedOrder order = query.chargedOrder(tenant, orderId).orElseThrow(() -> {
            LOG.warn("A receipt was asked for an order with no charged calculation order={}", orderId);
            return ReceiptProblems.predatesReceipts();
        });
        List<SoldLine> lines = query.soldLines(tenant, orderId);
        ReceiptAmounts amounts;
        try {
            amounts = ReceiptAmounts.of(order.snapshot(), ReceiptQuery.amountLines(order, lines));
        } catch (IllegalStateException broken) {
            // Printing a document that does not add up is worse than refusing to print one. The message carries
            // the amounts that disagree and no personal data.
            LOG.error("A receipt amount block does not reconcile order={} assertion={}", orderId,
                    broken.getMessage());
            throw broken;
        }
        LegalIdentity identity = restaurants.findLegalIdentity(tenant)
                .orElseThrow(() -> new IllegalStateException("The restaurant of a paid order no longer exists"));
        TaxSettings tax = identity.tax();

        long sequence = numbers.next(tenant);
        warnIfSeriesExhausted(tax, sequence);
        // The legal identity is the restaurant's as it stands now and is frozen here, but the registration
        // describes the sale, so it comes from the calculation the order was charged under: a restaurant that has
        // since switched to non-VAT must not turn a VAT-inclusive sale into a non-VAT one.
        // issuedAt is truncated to what timestamptz keeps, so the value this call returns is the value every
        // later read of the same row returns.
        Receipt receipt = receipts.saveAndFlush(Receipt.issue(tenant, orderId, order.snapshotId(), sequence,
                order.snapshot().vatRegistration(), identity.registeredName(), identity.tradeName(), tax,
                method(paymentMethod), amounts, clock.instant().truncatedTo(ChronoUnit.MICROS)));
        metrics.receiptIssued();
        LOG.info("Receipt issued order={} sequence={}", orderId, sequence);
        return receipt;
    }

    /**
     * Allocates the number and writes the row for one paid share of a tab. The caller has already established that
     * the share's own payment arrived.
     *
     * <p>There is one receipt per paid share and none for the tab: four diners paying four shares through four
     * payment instruments are four purchasers, each entitled to a document for what they paid, and one tab receipt
     * for the whole bill would overstate one diner's purchase fourfold and leave three with nothing. The point is
     * sharper for a statutory claim, which must be evidenced by an invoice naming the claimant and showing the
     * benefit on <em>their</em> consumption — something a tab-level document cannot do for four different payers.
     *
     * @throws org.springframework.dao.DataIntegrityViolationException when another request issued this share's
     *         receipt first, which the caller recovers from by re-reading it
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Receipt issueForShare(TenantId tenant, UUID shareId, String paymentMethod) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        ReceiptQuery.ChargedShare share = query.chargedShare(tenant, shareId).orElseThrow(() -> {
            LOG.warn("A receipt was asked for a share with no charged calculation share={}", shareId);
            return ReceiptProblems.predatesReceipts();
        });
        List<SoldLine> lines = query.shareLines(tenant, shareId);
        ReceiptAmounts amounts;
        try {
            amounts = ReceiptAmounts.of(share.snapshot(), ReceiptQuery.amountLines(share.snapshot(), lines));
        } catch (IllegalStateException broken) {
            LOG.error("A share receipt amount block does not reconcile share={} assertion={}", shareId,
                    broken.getMessage());
            throw broken;
        }
        LegalIdentity identity = restaurants.findLegalIdentity(tenant)
                .orElseThrow(() -> new IllegalStateException("The restaurant of a paid share no longer exists"));
        TaxSettings tax = identity.tax();
        long sequence = numbers.next(tenant);
        warnIfSeriesExhausted(tax, sequence);
        Receipt receipt = receipts.saveAndFlush(Receipt.issueForShare(tenant, shareId, share.snapshotId(),
                sequence, share.snapshot().vatRegistration(), identity.registeredName(), identity.tradeName(),
                tax, method(paymentMethod), amounts, clock.instant().truncatedTo(ChronoUnit.MICROS)));
        metrics.receiptIssued();
        LOG.info("Share receipt issued tabNumber={} sequence={}", share.tabNumber(), sequence);
        return receipt;
    }

    /**
     * Exhausting the authorized series never blocks a sale: the number is issued anyway, this line is logged, and
     * the settings screen and every register read report the exhaustion, which is a condition only an accountant
     * can clear. Refusing to issue would stop a restaurant trading over paperwork.
     */
    private static void warnIfSeriesExhausted(TaxSettings tax, long sequence) {
        if (tax.exhaustedAt(sequence)) {
            LOG.warn("The authorized invoice series is exhausted printedNumber={} seriesEnd={}",
                    tax.printedNumberAt(sequence), tax.invoiceSeriesEnd());
        }
    }

    /**
     * The payment method a receipt may print. Anything the provider named that is not one of the canonical methods
     * is printed as none rather than as an unverified string.
     */
    private static String method(String paymentMethod) {
        if (paymentMethod == null) {
            return null;
        }
        String canonical = paymentMethod.strip().toLowerCase(Locale.ROOT);
        return METHODS.contains(canonical) ? canonical : null;
    }
}
