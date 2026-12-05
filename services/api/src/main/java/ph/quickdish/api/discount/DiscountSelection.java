package ph.quickdish.api.discount;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The decision {@link BestEligibleDiscountSelector} reached and the evidence for it. This is internal working
 * state: it is never a component of a response body, because it holds two whole candidate calculations and the
 * superseded application ids. {@link RecordedDiscountSelection} is the response-side shape, and it is what the
 * stored selection row carries.
 *
 * @param supersededApplicationIds the comparable applications the statutory benefit replaced; empty unless
 *        {@code STATUTORY} was selected
 * @param merchantDiscountForgoneCentavos what the diner gave up by taking the statutory benefit, else zero
 * @param statutoryBenefitForgoneCentavos what they gave up by keeping the merchant promotion, else zero
 * @param excludedRewardLineCount the statutory-eligible lines a retained campaign priced, so the statutory
 *        candidate could not reach them
 * @param keptMerchantDiscountCentavos the merchant discount the statutory candidate keeps, which is never read
 *        off a snapshot
 */
public record DiscountSelection(
        DiscountSelectionOption selectedOption,
        DiscountSelectionReason reason,
        StatutoryCalculation merchantCandidate,
        StatutoryCalculation statutoryCandidate,
        Set<UUID> supersededApplicationIds,
        long merchantDiscountForgoneCentavos,
        long statutoryBenefitForgoneCentavos,
        int excludedRewardLineCount,
        long keptMerchantDiscountCentavos) {

    public DiscountSelection {
        Objects.requireNonNull(selectedOption, "selectedOption");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(merchantCandidate, "merchantCandidate");
        Objects.requireNonNull(statutoryCandidate, "statutoryCandidate");
        supersededApplicationIds = Set.copyOf(supersededApplicationIds);
    }

    /** The calculation to persist. */
    public StatutoryCalculation selected() {
        return selectedOption == DiscountSelectionOption.MERCHANT ? merchantCandidate : statutoryCandidate;
    }
}
