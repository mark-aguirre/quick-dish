package ph.quickdish.api.receipt;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.ordering.PublicOrderView;
import ph.quickdish.api.payment.RefundStatus;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.tenant.VatRegistration;

/**
 * The receipt response bodies. Immutable, never an entity. No body carries a restaurant, table, product, claim or
 * payment identifier, no storage key, no credential, no token and no unmasked provider reference, and the diner's
 * copy never carries the claim holder's name: the order token is a bearer capability anyone holding the order link
 * may have. Money is whole PHP centavos.
 */
public final class ReceiptViews {

    private ReceiptViews() {
    }

    /**
     * One paid order's receipt.
     *
     * @param official false unless the restaurant entered permit information, which heads the document
     *        "System-generated receipt" and claims no BIR accreditation
     * @param notice the standing non-accreditation sentence, printed on every copy
     * @param statutoryDiscount the Senior or PWD claim as it was charged, or null for an order with no claim that
     *        priced it
     */
    public record ReceiptView(
            String receiptNumber,
            Instant issuedAt,
            boolean official,
            String notice,
            RestaurantView restaurant,
            OrderView order,
            PaymentView payment,
            List<TenderView> tenders,
            AmountsView amounts,
            List<LineView> lines,
            StatutoryDiscountView statutoryDiscount,
            List<PromotionView> promotions,
            List<CreditNoteView> creditNotes,
            String currency) {
    }

    /**
     * The legal identity frozen when the receipt was issued, so a later settings edit never rewrites it. The
     * permit fields and the series prefix are the restaurant's own registration data, printed verbatim; none of
     * them is a claim about this product's accreditation.
     *
     * @param invoiceSeriesPrefix the prefix this receipt's number was printed with, or null for one numbered
     *        before the restaurant entered a series
     */
    public record RestaurantView(
            String registeredName,
            String tradeName,
            String tin,
            String businessAddress,
            String branchCode,
            String birPermit,
            String invoiceSeries,
            String birPermitNumber,
            String birMin,
            String birSerialNumber,
            String birAccreditationNumber,
            LocalDate birPermitValidUntil,
            String invoiceSeriesPrefix,
            VatRegistration vatRegistration) {
    }

    /** The sale, by the labels and the number the diner already holds. */
    public record OrderView(String orderNumber, Instant placedAt, String tableLabel, String chairLabel,
            OrderStatus status, Instant cancelledAt) {
    }

    /**
     * How the sale was settled. Any BIR report sorts by {@code settledAt}, never by the receipt number.
     *
     * @param tenderedCentavos what the customer handed over, for a cash sale; null for a provider payment
     * @param changeCentavos what was given back, for a cash sale; null for a provider payment. Zero is a tender
     *        with no change, not a missing figure, which is why the pair is nullable rather than zero-defaulted
     */
    public record PaymentView(String method, Instant settledAt, String maskedProviderId, Long tenderedCentavos,
            Long changeCentavos) {
    }

    /**
     * One tender that settled this sale. A bill may be paid with several — PHP 500 in cash and PHP 300 on a card
     * are two of them — and a receipt has to show every one, because a document that named only the last would
     * understate what the diner handed over. An undivided sale has exactly one, which repeats the
     * {@code payment} block above rather than contradicting it.
     *
     * @param amountCentavos how much of the bill this tender settled, which for cash is not what was handed over
     * @param tenderedCentavos what the customer handed over for a cash tender; null for a provider tender
     * @param changeCentavos what went back, computed against this tender alone; null for a provider tender
     */
    public record TenderView(String method, long amountCentavos, Long tenderedCentavos, Long changeCentavos,
            Instant settledAt) {
    }

    /**
     * The BIR amount block.
     *
     * @param refundedCentavos what has gone back to the diner, counting refunds that succeeded
     * @param netOfRefundsCentavos the charged total less what went back
     */
    public record AmountsView(
            long grossCentavos,
            long merchantDiscountCentavos,
            long serviceChargeCentavos,
            long vatableSalesCentavos,
            long vatAmountCentavos,
            long vatExemptSalesCentavos,
            long zeroRatedSalesCentavos,
            long nonVatSalesCentavos,
            long statutoryDiscountCentavos,
            long totalDueCentavos,
            long refundedCentavos,
            long netOfRefundsCentavos) {

        static AmountsView of(ReceiptAmounts amounts, long refundedCentavos) {
            return new AmountsView(amounts.grossCentavos(), amounts.merchantDiscountCentavos(),
                    amounts.serviceChargeCentavos(),
                    amounts.vatableSalesCentavos(), amounts.vatAmountCentavos(), amounts.vatExemptSalesCentavos(),
                    amounts.zeroRatedSalesCentavos(), amounts.nonVatSalesCentavos(),
                    amounts.statutoryDiscountCentavos(), amounts.totalDueCentavos(), refundedCentavos,
                    Math.subtractExact(amounts.totalDueCentavos(), refundedCentavos));
        }
    }

    /** One line as it was sold, with the tax class it was sold under. */
    public record LineView(String name, int quantity, long unitPriceCentavos, long lineTotalCentavos,
            long merchantDiscountCentavos, long netLineTotalCentavos, TaxTreatment taxTreatment,
            boolean statutoryDiscountEligible, int cancelledQuantity, String promotionLabel, String bundleLabel,
            List<PublicOrderView.Modifier> modifiers) {
    }

    /**
     * The claim as it was charged. It carries the masked reference only; the holder's name is staff-only.
     *
     * @param status the claim's state now, so a claim decided after the receipt was issued reads as decided while
     *        the amounts never move
     */
    public record StatutoryDiscountView(StatutoryClaimType type, StatutoryClaimStatus status,
            String maskedIdReference, String idType, long vatExemptCentavos, long discountCentavos) {
    }

    /** One merchant promotion as the order received it. It names no campaign. */
    public record PromotionView(String name, PromotionType type, long discountCentavos, boolean granted) {
    }

    /**
     * One refund of this order, stated as a credit note against the receipt. It carries no staff note and no
     * provider claim link.
     *
     * @param creditNoteNumber the receipt's number and the refund's ordinal over every refund of the order, so it
     *        keeps its meaning when a later refund fails
     * @param lines the refunded lines of a by-line refund; empty for a full or by-amount refund, which names none
     */
    public record CreditNoteView(String creditNoteNumber, UUID refundId, Instant issuedAt,
            OrderActionReason reasonCode, long amountCentavos, long grossCentavos, long merchantDiscountCentavos,
            long serviceChargeCentavos,
            long vatableSalesCentavos, long vatAmountCentavos, long vatExemptSalesCentavos,
            long zeroRatedSalesCentavos, long nonVatSalesCentavos, long statutoryDiscountCentavos,
            RefundStatus status, List<CreditNoteLineView> lines) {
    }

    public record CreditNoteLineView(String name, int quantity, long amountCentavos) {
    }

    /**
     * The receipt as the restaurant reads it.
     *
     * @param statutoryCustomerName the claim holder's name, decrypted for the restaurant that verified the ID, or
     *        null when the order has no claim
     * @param reprint true when a print of this receipt was already recorded
     */
    public record StaffReceiptView(UUID receiptId, ReceiptView receipt, String statutoryCustomerName,
            List<PrintView> prints, boolean reprint) {
    }

    /** One recorded print, from the insert-only trail. */
    public record PrintView(UUID id, Instant printedAt, String printedByName, boolean reprint) {

        static PrintView of(ReceiptPrint print) {
            return new PrintView(print.getId(), print.getPrintedAt(), print.getPrintedByName(),
                    print.isReprint());
        }
    }
}
