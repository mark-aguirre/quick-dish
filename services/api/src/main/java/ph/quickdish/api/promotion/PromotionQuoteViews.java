package ph.quickdish.api.promotion;

import java.util.List;
import java.util.UUID;
import ph.quickdish.api.discount.DiscountSelectionOption;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionEvaluation.CodeOutcome;

/**
 * Customer-safe projections of one advisory quote. Amounts are whole PHP centavos and reconcile exactly:
 * every line's net is its gross minus its merchant discount, and the line discounts sum to the order's
 * merchant discount. Nothing here identifies a promotion, a revision, a budget or a usage counter.
 */
public final class PromotionQuoteViews {

    public static final String CURRENCY = "PHP";

    private PromotionQuoteViews() {
    }

    /**
     * What the cart would cost right now. Advisory only: no order, reservation, usage or analytics event exists.
     *
     * @param serviceChargeCentavos the restaurant's service charge on {@code postPromotionSubtotalCentavos}. A
     *        cart that also names a claim intent will pay it on the statutory payable instead, so this is the
     *        merchant option's charge and checkout states the final one
     * @param amountDueCentavos {@code postPromotionSubtotalCentavos + serviceChargeCentavos}
     * @param statutoryComparison what each of the two lawful options would cost this cart, or null when the quote
     *        carried no claim intent and when the comparison could not be built
     */
    public record QuoteView(
            long grossCentavos,
            long merchantDiscountCentavos,
            long postPromotionSubtotalCentavos,
            int serviceChargeRateBasisPoints,
            long serviceChargeCentavos,
            long amountDueCentavos,
            String currency,
            List<QuoteLineView> lines,
            List<QuotePromotionView> promotions,
            List<QuoteRewardLineView> rewardLines,
            QuoteCodeView promoCode,
            StatutoryComparisonView statutoryComparison) {

        public QuoteView {
            lines = List.copyOf(lines);
            promotions = List.copyOf(promotions);
            rewardLines = List.copyOf(rewardLines);
        }
    }

    /**
     * What the merchant promotions and the statutory Senior Citizen/PWD benefit would each cost this cart, so a
     * diner can see the choice before they check out. The two are alternatives on the same eligible amount, never
     * a stack. Advisory: nothing is stored, no claim is created, and checkout decides again from its own rows.
     *
     * @param recommendedOption the option the selector would take by default, which is the lower payable
     * @param merchantSelectable whether the diner may lawfully keep the merchant promotion; false when it costs
     *        them more than the statutory benefit, which the server refuses at checkout
     * @param excludedRewardLineCount how many statutory-eligible lines the statutory option could not reach
     *        because a Buy-one-get-one, free-item or bundle campaign priced them
     */
    public record StatutoryComparisonView(
            long merchantPayableCentavos,
            long statutoryPayableCentavos,
            DiscountSelectionOption recommendedOption,
            boolean merchantSelectable,
            int excludedRewardLineCount) {
    }

    /** One quoted cart line, addressed by its position in the request. */
    public record QuoteLineView(
            int position,
            long grossCentavos,
            long merchantDiscountCentavos,
            long netCentavos) {
    }

    /** One promotion the server would apply, named as the diner sees it. */
    public record QuotePromotionView(
            String name,
            PromotionType type,
            ActivationMode activation,
            String offer,
            long discountCentavos) {
    }

    /**
     * A reward item a promotion would add to the order: the menu product, how many, its catalog price and what
     * the campaign gives away of it. {@code discountCentavos} equals the gross when the item is free.
     *
     * @param promotionName the campaign that gives it, named as the restaurant published it
     */
    public record QuoteRewardLineView(
            UUID productId,
            String productName,
            int quantity,
            long unitPriceCentavos,
            long discountCentavos,
            String promotionName) {
    }

    /**
     * What happened to the entered code. {@code UNAVAILABLE} is one generic outcome for an unknown, foreign,
     * expired, paused, exhausted or ineligible code, so a diner cannot probe another restaurant's codes.
     * {@code code} echoes the normalised code only when it was applied.
     */
    public record QuoteCodeView(CodeOutcome outcome, String code) {
    }
}
