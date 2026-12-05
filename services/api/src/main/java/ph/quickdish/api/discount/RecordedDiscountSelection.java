package ph.quickdish.api.discount;

/**
 * One stored row of order_discount_selections, as every response carries it. This is the only selection shape that
 * leaves this package on a response path: the selector's own {@link DiscountSelection} holds two candidate
 * calculations and the superseded application ids, which are internal and are not persisted in that shape.
 *
 * <p>{@code keptMerchantDiscountCentavos} is deliberately not a component: it is an accounting value of the stored
 * row, not something a response publishes. {@code customerPreference} is always null in release 1 and exists from
 * release 1 so the record shape never moves between releases.
 */
public record RecordedDiscountSelection(
        String selectionVersion,
        DiscountSelectionOption selectedOption,
        DiscountSelectionReason reason,
        long merchantPayableCentavos,
        long statutoryPayableCentavos,
        long merchantDiscountForgoneCentavos,
        long statutoryBenefitForgoneCentavos,
        int excludedRewardLineCount,
        boolean provisional,
        DiscountPreference customerPreference) {
}
