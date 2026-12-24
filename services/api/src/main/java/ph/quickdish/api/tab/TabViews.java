package ph.quickdish.api.tab;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.ordering.PublicOrderView;
import ph.quickdish.api.payment.CheckoutStart;
import ph.quickdish.api.payment.OrderRefundViews;

/**
 * What the diner's app and the staff console read about a tab.
 *
 * <p>No diner-facing view carries a restaurant, table, chair, product, claim or payment identifier, no tab token
 * and never the claim holder's name: a tab token is a bearer capability, so the public copy withholds what the
 * staff copy shows. No staff view carries the tab token, a scene token, a provider session id or a checkout URL
 * either.
 */
public final class TabViews {

    private TabViews() {
    }

    /**
     * The tab a diner just opened or joined, with the capability that reads it. The BFF keeps {@code tabToken} in
     * an HttpOnly cookie and sends the browser only the tab's public id.
     */
    public record TabSession(String tabToken, Tab tab) {
    }

    /**
     * One table's running bill as the diners see it.
     *
     * @param amountDueCentavos the payable plus the service charge; a running total while the tab is open and
     *        frozen while a split plan is live
     * @param split the live plan, or null while the tab has none
     */
    public record Tab(
            UUID publicId,
            int tabNumber,
            String tableLabel,
            TabStatus status,
            Instant openedAt,
            List<Round> rounds,
            long grossCentavos,
            long merchantDiscountCentavos,
            long payableCentavos,
            int serviceChargeRateBasisPoints,
            long serviceChargeCentavos,
            long amountDueCentavos,
            long paidCentavos,
            Split split) {
    }

    /**
     * One order placed on the tab. A tab round is never {@code AWAITING_PAYMENT}: it is cooked before it is paid
     * for, which is the whole feature.
     *
     * @param netCentavos what this round contributes to the bill, which is zero for a cancelled one
     */
    public record Round(
            UUID publicId,
            int roundSequence,
            Instant placedAt,
            OrderStatus status,
            String chairLabel,
            List<RoundItem> lines,
            long netCentavos) {
    }

    /**
     * One line of a round, as the order status page shows it plus the stored line id a split assignment names.
     *
     * <p>The id is the one identifier a diner's view of a tab carries, and it is carried on purpose: splitting by
     * item or by seat means saying which units belong to which share, and a unit has to be nameable to be
     * assigned. It is not a credential. It is readable only with this tab's token, it names nothing outside this
     * tab, and {@code createSplit} still resolves every assignment against the tab's own live lines and refuses
     * one that is not there, so holding the id grants nothing that holding the token did not already grant.
     *
     * <p>The fields are flat rather than a nested item because the contract states this payload as
     * {@code PublicOrderItem} extended, exactly as {@code StaffOrderItem} is, and a nested object would be a
     * different document.
     */
    public record RoundItem(
            UUID orderItemId,
            String name,
            int quantity,
            long unitPriceCentavos,
            String note,
            long lineTotalCentavos,
            long merchantDiscountCentavos,
            long netLineTotalCentavos,
            String promotionLabel,
            String bundleLabel,
            List<PublicOrderView.Modifier> modifiers,
            int cancelledQuantity) {

        /** The diner's line, built from the shared one so the two can never state different amounts. */
        static RoundItem of(UUID orderItemId, PublicOrderView.Item item) {
            return new RoundItem(orderItemId, item.name(), item.quantity(), item.unitPriceCentavos(), item.note(),
                    item.lineTotalCentavos(), item.merchantDiscountCentavos(), item.netLineTotalCentavos(),
                    item.promotionLabel(), item.bundleLabel(), item.modifiers(), item.cancelledQuantity());
        }
    }

    /** The live plan that turns the tab's amount due into shares, which sum to it exactly. */
    public record Split(UUID id, TabSplitMode mode, int shareCount, long amountDueCentavos, List<Share> shares) {
    }

    /**
     * One payer's part of the bill.
     *
     * @param merchantDiscountCentavos the restaurant's promotion this share kept
     * @param statutoryDiscountCentavos the Senior or PWD benefit it was given, which is zero unless it carries a
     *        verified claim and that option was the better lawful one. The diner therefore sees which of the two
     *        they got, never both
     * @param receiptAvailable true once the share is paid, which is when its receipt can be read
     */
    public record Share(
            UUID id,
            int shareIndex,
            String label,
            TabShareStatus status,
            long payableCentavos,
            long merchantDiscountCentavos,
            long statutoryDiscountCentavos,
            long serviceChargeCentavos,
            long amountDueCentavos,
            boolean receiptAvailable,
            PublicOrderView.StatutoryClaim statutoryClaim) {
    }

    /**
     * The hosted checkout for one share. It names the share rather than an order, because a tab round has no
     * payment of its own and this money was paid against the tab, and it carries no access token: the tab token
     * the caller already holds reads the share and its receipt.
     */
    public record ShareCheckoutStart(CheckoutStart.State state, UUID shareId, String checkoutUrl,
            long amountCentavos, String currency) {
    }

    /** One tab as the console lists it. */
    public record StaffTabSummary(
            UUID id,
            int tabNumber,
            String tableLabel,
            TabStatus status,
            TabCloseReason closedReason,
            Instant openedAt,
            Instant closedAt,
            Instant flaggedAt,
            long roundCount,
            long shareCount,
            long paidShareCount,
            long amountDueCentavos,
            long paidCentavos,
            long unpaidCentavos,
            String currency) {
    }

    /** One page of tabs, newest first. */
    public record StaffTabPage(List<StaffTabSummary> items, int page, int size, long totalElements,
            int totalPages) {
    }

    /**
     * The summary plus the rounds the kitchen has and the shares the money hangs off. The summary's fields are
     * repeated here rather than nested, because the contract states this payload as the summary extended and a
     * nested object would be a different document.
     */
    public record StaffTabDetail(
            UUID id,
            int tabNumber,
            String tableLabel,
            TabStatus status,
            TabCloseReason closedReason,
            Instant openedAt,
            Instant closedAt,
            Instant flaggedAt,
            long roundCount,
            long shareCount,
            long paidShareCount,
            long amountDueCentavos,
            long paidCentavos,
            long unpaidCentavos,
            String currency,
            int serviceChargeRateBasisPoints,
            long serviceChargeCentavos,
            long grossCentavos,
            long merchantDiscountCentavos,
            long payableCentavos,
            Split split,
            List<StaffRound> rounds,
            List<StaffShare> shares) {

        /** The detail of one tab, built from its summary so the two can never state different counts. */
        static StaffTabDetail of(StaffTabSummary summary, int serviceChargeRateBasisPoints,
                long serviceChargeCentavos, long grossCentavos, long merchantDiscountCentavos,
                long payableCentavos, Split split, List<StaffRound> rounds, List<StaffShare> shares) {
            return new StaffTabDetail(summary.id(), summary.tabNumber(), summary.tableLabel(), summary.status(),
                    summary.closedReason(), summary.openedAt(), summary.closedAt(), summary.flaggedAt(),
                    summary.roundCount(), summary.shareCount(), summary.paidShareCount(),
                    summary.amountDueCentavos(), summary.paidCentavos(), summary.unpaidCentavos(),
                    summary.currency(), serviceChargeRateBasisPoints, serviceChargeCentavos, grossCentavos,
                    merchantDiscountCentavos, payableCentavos, split, rounds, shares);
        }
    }

    /**
     * One round of the tab as the console shows it.
     *
     * @param publicId the round as a split assignment names it, which is the same id the diner's view carries.
     *        Staff preparing a by-item plan name a round by this and a line by its {@code orderItemId}
     * @param lines the round's own lines, read from the same source the diner's view reads, so the two can never
     *        state different lines
     * @param cancellable false once any share covering this round is paid: cancelling served, paid food has to
     *        move money, and the path that moves money is the refund path
     */
    public record StaffRound(
            UUID orderId,
            UUID publicId,
            String orderNumber,
            int roundSequence,
            String chairLabel,
            OrderStatus status,
            Instant placedAt,
            long netCentavos,
            List<RoundItem> lines,
            boolean cancellable) {
    }

    /**
     * The share with what the console needs to settle, void or refund it.
     *
     * @param receiptNumber null until the receipt is issued, which the first read of it does
     */
    public record StaffShare(
            UUID id,
            int shareIndex,
            String label,
            TabShareStatus status,
            long payableCentavos,
            long merchantDiscountCentavos,
            long statutoryDiscountCentavos,
            long serviceChargeCentavos,
            long amountDueCentavos,
            boolean receiptAvailable,
            PublicOrderView.StatutoryClaim statutoryClaim,
            String paymentReference,
            Instant paidAt,
            String receiptNumber,
            List<OrderRefundViews.Refund> refunds) {

        /** The staff copy of one share, built from the diner's so the two can never state different amounts. */
        static StaffShare of(Share share, String paymentReference, Instant paidAt, String receiptNumber,
                List<OrderRefundViews.Refund> refunds) {
            return new StaffShare(share.id(), share.shareIndex(), share.label(), share.status(),
                    share.payableCentavos(), share.merchantDiscountCentavos(), share.statutoryDiscountCentavos(),
                    share.serviceChargeCentavos(), share.amountDueCentavos(), share.receiptAvailable(),
                    share.statutoryClaim(), paymentReference, paidAt, receiptNumber, refunds);
        }
    }
}
