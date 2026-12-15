package ph.quickdish.api.discount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.discount.SelectionInput.SelectionAdjustment;
import ph.quickdish.api.discount.SelectionInput.SelectionApplication;
import ph.quickdish.api.discount.SelectionInput.SelectionLine;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;

/**
 * The one legal rule in the system, tested without a database: the two candidate identities, the classification
 * that decides which merchant promotions compete with the statutory benefit, the eight ordered decision rules and
 * the two failure modes a caller must be able to tell apart.
 */
class BestEligibleDiscountSelectorTest {

    private static final UUID CAMPAIGN = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID OTHER_CAMPAIGN = UUID.fromString("00000000-0000-0000-0000-0000000000a2");

    private final BestEligibleDiscountSelector selector = new BestEligibleDiscountSelector();

    // ------------------------------------------------------------------------------ the worked examples

    @ParameterizedTest(name = "{0}")
    @MethodSource("workedExamples")
    void theWorkedExamplesSelectTheirApprovedOutcomeAndAmounts(Example example) {
        DiscountSelection selection = selector.select(example.input());

        assertThat(selection.selectedOption()).isEqualTo(example.option());
        assertThat(selection.reason()).isEqualTo(example.reason());
        assertThat(selection.merchantCandidate().payableCentavos()).isEqualTo(example.merchantPayable());
        assertThat(selection.statutoryCandidate().payableCentavos()).isEqualTo(example.statutoryPayable());
        assertThat(selection.selected().payableCentavos()).isEqualTo(
                example.option() == DiscountSelectionOption.MERCHANT
                        ? example.merchantPayable() : example.statutoryPayable());
        assertThat(selection.merchantDiscountForgoneCentavos()).isEqualTo(example.merchantForgone());
        assertThat(selection.statutoryBenefitForgoneCentavos()).isEqualTo(example.statutoryForgone());
        assertThat(selection.excludedRewardLineCount()).isEqualTo(example.excludedRewardLines());
        assertThat(selection.keptMerchantDiscountCentavos()).isEqualTo(example.keptMerchantDiscount());
        assertThat(selection.supersededApplicationIds()).isEqualTo(example.superseded());
    }

    private static Stream<Example> workedExamples() {
        return Stream.of(
                // E1 - one eligible VATABLE line of 100000 with a 30% campaign. The deal pays less.
                new Example("E1 merchant wins",
                        verified(List.of(line(0, 100_000, 30_000, true)),
                                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 30_000)),
                                List.of(adjustment(CAMPAIGN, 0, 30_000))),
                        DiscountSelectionOption.MERCHANT, DiscountSelectionReason.MERCHANT_LOWER_PAYABLE,
                        70_000, 71_429, 0, 28_571, 0, 0, Set.of()),
                // E2 - the same line with a 10% campaign. The statutory benefit pays less and supersedes it.
                new Example("E2 statutory wins",
                        verified(List.of(line(0, 100_000, 10_000, true)),
                                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 10_000)),
                                List.of(adjustment(CAMPAIGN, 0, 10_000))),
                        DiscountSelectionOption.STATUTORY, DiscountSelectionReason.STATUTORY_LOWER_PAYABLE,
                        90_000, 71_429, 10_000, 0, 0, 0, Set.of(CAMPAIGN)),
                // E3 - per-line exclusivity: the deal sits on a non-eligible line, so it competes with nothing.
                new Example("E3 per-line exclusivity keeps a non-eligible-line deal",
                        verified(List.of(line(0, 100_000, 0, true), line(1, 50_000, 5_000, false)),
                                List.of(application(CAMPAIGN, PromotionType.FIXED_AMOUNT, 5_000)),
                                List.of(adjustment(CAMPAIGN, 1, 5_000))),
                        DiscountSelectionOption.STATUTORY, DiscountSelectionReason.STATUTORY_LOWER_PAYABLE,
                        145_000, 116_429, 0, 0, 0, 5_000, Set.of()),
                // E4 - a free item stays free, and the statutory benefit still applies to the purchased line.
                new Example("E4 free-item carve-out, statutory still applies",
                        verified(List.of(line(0, 100_000, 0, true), rewardLine(1, 20_000, 20_000, true)),
                                List.of(application(CAMPAIGN, PromotionType.FREE_ITEM, 20_000)),
                                List.of(adjustment(CAMPAIGN, 1, 20_000))),
                        DiscountSelectionOption.STATUTORY, DiscountSelectionReason.STATUTORY_LOWER_PAYABLE,
                        100_000, 71_429, 0, 0, 1, 20_000, Set.of()),
                // E5 - a BOGO prices the only eligible line, so there is no statutory benefit to grant.
                new Example("E5 partial reward leaves no eligible amount",
                        verified(List.of(line(0, 100_000, 25_000, true)),
                                List.of(application(CAMPAIGN, PromotionType.BUY_X_GET_Y, 25_000)),
                                List.of(adjustment(CAMPAIGN, 0, 25_000))),
                        DiscountSelectionOption.MERCHANT, DiscountSelectionReason.NO_STATUTORY_BENEFIT,
                        75_000, 75_000, 0, 0, 1, 25_000, Set.of()),
                // E6 - a mixed application is forgone whole, and the comparison prices the whole loss.
                new Example("E6 mixed application forgone whole",
                        verified(List.of(line(0, 40_000, 4_000, true), line(1, 10_000, 1_000, false)),
                                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 5_000)),
                                List.of(adjustment(CAMPAIGN, 0, 4_000), adjustment(CAMPAIGN, 1, 1_000))),
                        DiscountSelectionOption.STATUTORY, DiscountSelectionReason.STATUTORY_LOWER_PAYABLE,
                        45_000, 38_571, 5_000, 0, 0, 0, Set.of(CAMPAIGN)),
                // E7 - a comparable application on a bundle-locked eligible line competes with nothing, so it is
                // kept and its discount appears in M_K.
                new Example("E7 comparable application on a locked eligible line is kept",
                        verified(List.of(line(0, 100_000, 0, true), bundleLine(1, 50_000, 15_000, true)),
                                List.of(application(CAMPAIGN, PromotionType.BUNDLE, 10_000),
                                        application(OTHER_CAMPAIGN, PromotionType.PERCENTAGE, 5_000)),
                                List.of(adjustment(CAMPAIGN, 1, 10_000), adjustment(OTHER_CAMPAIGN, 1, 5_000))),
                        DiscountSelectionOption.STATUTORY, DiscountSelectionReason.STATUTORY_LOWER_PAYABLE,
                        135_000, 106_429, 0, 0, 1, 15_000, Set.of()));
    }

    @Test
    void aCampaignOnALockedEligibleLineIsKeptRatherThanDroppedSoTheDinerIsNotOvercharged() {
        DiscountSelection selection = selector.select(verified(
                List.of(line(0, 100_000, 0, true), bundleLine(1, 50_000, 15_000, true)),
                List.of(application(CAMPAIGN, PromotionType.BUNDLE, 10_000),
                        application(OTHER_CAMPAIGN, PromotionType.PERCENTAGE, 5_000)),
                List.of(adjustment(CAMPAIGN, 1, 10_000), adjustment(OTHER_CAMPAIGN, 1, 5_000))));

        assertThat(selection.keptMerchantDiscountCentavos()).as("the bundle and the kept percentage")
                .isEqualTo(15_000);
        assertThat(selection.statutoryCandidate().payableCentavos())
                .as("reading the footprint over the raw eligibility flag would charge 111429")
                .isEqualTo(106_429);
        assertThat(selection.supersededApplicationIds()).isEmpty();
        assertThat(selection.statutoryCandidate().merchantDiscountCentavos()).isEqualTo(15_000);
        assertThat(selection.statutoryCandidate().eligibleGrossCentavos()).isEqualTo(100_000);
    }

    // ------------------------------------------------------------------------------- the two candidates

    @Test
    void theMerchantCandidateIsTheOrderAsItWasSoldWithNoStatutoryFieldAtAll() {
        DiscountSelection selection = selector.select(verified(
                List.of(line(0, 100_000, 30_000, true)),
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 30_000)),
                List.of(adjustment(CAMPAIGN, 0, 30_000))));

        StatutoryCalculation merchant = selection.merchantCandidate();
        assertThat(merchant.grossCentavos()).isEqualTo(100_000);
        assertThat(merchant.merchantDiscountCentavos()).isEqualTo(30_000);
        assertThat(merchant.postPromotionGrossCentavos()).isEqualTo(70_000);
        assertThat(merchant.eligibleGrossCentavos()).isZero();
        assertThat(merchant.eligibleBaseCentavos()).isZero();
        assertThat(merchant.vatExemptCentavos()).isZero();
        assertThat(merchant.discountCentavos()).isZero();
        assertThat(merchant.nonEligibleCentavos()).isEqualTo(70_000);
        assertThat(merchant.payableCentavos()).isEqualTo(70_000);
    }

    @Test
    void theStatutoryCandidateTakesTheBenefitFromTheUndiscountedEligibleAmount() {
        DiscountSelection selection = selector.select(verified(
                List.of(line(0, 100_000, 10_000, true)),
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 10_000)),
                List.of(adjustment(CAMPAIGN, 0, 10_000))));

        StatutoryCalculation statutory = selection.statutoryCandidate();
        assertThat(statutory.grossCentavos()).isEqualTo(100_000);
        assertThat(statutory.merchantDiscountCentavos()).as("every dropped deal is forgone").isZero();
        assertThat(statutory.eligibleGrossCentavos()).as("the full catalog gross of the eligible line")
                .isEqualTo(100_000);
        assertThat(statutory.eligibleBaseCentavos()).isEqualTo(89_286);
        assertThat(statutory.vatExemptCentavos()).isEqualTo(10_714);
        assertThat(statutory.discountCentavos()).isEqualTo(17_857);
        assertThat(statutory.payableCentavos()).isEqualTo(71_429);
    }

    @Test
    void aClaimedOrderWithNoCampaignAtAllStillComparesTwoCandidates() {
        DiscountSelection selection = selector.select(verified(
                List.of(line(0, 112_000, 0, true)), List.of(), List.of()));

        assertThat(selection.selectedOption()).isEqualTo(DiscountSelectionOption.STATUTORY);
        assertThat(selection.reason()).isEqualTo(DiscountSelectionReason.STATUTORY_LOWER_PAYABLE);
        assertThat(selection.merchantCandidate().payableCentavos()).isEqualTo(112_000);
        assertThat(selection.statutoryCandidate().payableCentavos()).isEqualTo(80_000);
        assertThat(selection.keptMerchantDiscountCentavos()).isZero();
        assertThat(selection.merchantDiscountForgoneCentavos()).isZero();
        assertThat(selection.supersededApplicationIds()).isEmpty();
    }

    @Test
    void theEligibleBaseIsAggregatedBeforeItIsRounded() {
        DiscountSelection selection = selector.select(verified(
                List.of(line(0, 5, 0, true), line(1, 5, 0, true), line(2, 5, 0, true)), List.of(), List.of()));

        StatutoryCalculation statutory = selection.statutoryCandidate();
        assertThat(statutory.eligibleBaseCentavos()).as("per-line rounding would give 12").isEqualTo(13);
        assertThat(statutory.vatExemptCentavos()).isEqualTo(2);
        assertThat(statutory.discountCentavos()).isEqualTo(3);
        assertThat(statutory.payableCentavos()).isEqualTo(10);
    }

    // ------------------------------------------------------------------------------------ classification

    @Test
    void aRetainedCampaignIsNeverSupersededAndLocksTheLineItPriced() {
        DiscountSelection selection = selector.select(verified(
                List.of(line(0, 100_000, 0, true), rewardLine(1, 20_000, 20_000, true)),
                List.of(application(CAMPAIGN, PromotionType.FREE_ITEM, 20_000)),
                List.of(adjustment(CAMPAIGN, 1, 20_000))));

        assertThat(selection.supersededApplicationIds()).isEmpty();
        assertThat(selection.excludedRewardLineCount()).isOne();
        assertThat(selection.keptMerchantDiscountCentavos()).isEqualTo(20_000);
        assertThat(selection.statutoryCandidate().eligibleGrossCentavos())
                .as("the locked reward line contributes nothing").isEqualTo(100_000);
    }

    @Test
    void aLockedLineThatWasNeverStatutoryEligibleIsNotCounted() {
        DiscountSelection selection = selector.select(verified(
                List.of(line(0, 100_000, 0, true), rewardLine(1, 20_000, 20_000, false)),
                List.of(application(CAMPAIGN, PromotionType.FREE_ITEM, 20_000)),
                List.of(adjustment(CAMPAIGN, 1, 20_000))));

        assertThat(selection.excludedRewardLineCount())
                .as("the count is the eligible lines the benefit could not reach").isZero();
    }

    @Test
    void twoCampaignsAreClassifiedIndependentlyOnOneOrder() {
        DiscountSelection selection = selector.select(verified(
                List.of(line(0, 100_000, 10_000, true), line(1, 50_000, 5_000, false)),
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 10_000),
                        application(OTHER_CAMPAIGN, PromotionType.FIXED_AMOUNT, 5_000)),
                List.of(adjustment(CAMPAIGN, 0, 10_000), adjustment(OTHER_CAMPAIGN, 1, 5_000))));

        assertThat(selection.supersededApplicationIds()).containsExactly(CAMPAIGN);
        assertThat(selection.merchantDiscountForgoneCentavos()).isEqualTo(10_000);
        assertThat(selection.keptMerchantDiscountCentavos()).isEqualTo(5_000);
        assertThat(selection.statutoryCandidate().payableCentavos()).isEqualTo(116_429);
    }

    // --------------------------------------------------------------------------- the decision procedure

    @Test
    void aRejectedClaimKeepsTheMerchantPromotionWhateverTheComparisonSays() {
        DiscountSelection selection = selector.select(input(StatutoryClaimStatus.REJECTED,
                DiscountPreference.BEST, List.of(line(0, 100_000, 10_000, true)),
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 10_000)),
                List.of(adjustment(CAMPAIGN, 0, 10_000))));

        assertThat(selection.selectedOption()).isEqualTo(DiscountSelectionOption.MERCHANT);
        assertThat(selection.reason()).isEqualTo(DiscountSelectionReason.CLAIM_REJECTED);
        assertThat(selection.selected().payableCentavos()).as("the amount the order was sold with")
                .isEqualTo(90_000);
        assertThat(selection.supersededApplicationIds()).isEmpty();
        assertThat(selection.statutoryBenefitForgoneCentavos()).isEqualTo(28_571);
        assertThat(selection.merchantDiscountForgoneCentavos()).isZero();
    }

    @Test
    void rejectionIsDecidedBeforeAnyPreferenceIsRead() {
        DiscountSelection selection = selector.select(input(StatutoryClaimStatus.REJECTED,
                DiscountPreference.STATUTORY, List.of(line(0, 100_000, 10_000, true)),
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 10_000)),
                List.of(adjustment(CAMPAIGN, 0, 10_000))));

        assertThat(selection.reason()).isEqualTo(DiscountSelectionReason.CLAIM_REJECTED);
    }

    @Test
    void anOrderWithNoStatutoryBenefitIsDecidedBeforeAnyPreferenceIsRead() {
        DiscountSelection selection = selector.select(input(StatutoryClaimStatus.PENDING,
                DiscountPreference.STATUTORY, List.of(line(0, 100_000, 25_000, true)),
                List.of(application(CAMPAIGN, PromotionType.BUY_X_GET_Y, 25_000)),
                List.of(adjustment(CAMPAIGN, 0, 25_000))));

        assertThat(selection.selectedOption()).isEqualTo(DiscountSelectionOption.MERCHANT);
        assertThat(selection.reason()).isEqualTo(DiscountSelectionReason.NO_STATUTORY_BENEFIT);
        assertThat(selection.statutoryBenefitForgoneCentavos()).as("there was no benefit to forgo").isZero();
        assertThat(selection.excludedRewardLineCount()).isOne();
    }

    @Test
    void anOrderWithNoEligibleLineAtAllAlsoHasNoStatutoryBenefit() {
        DiscountSelection selection = selector.select(verified(
                List.of(line(0, 50_000, 0, false)), List.of(), List.of()));

        assertThat(selection.reason()).isEqualTo(DiscountSelectionReason.NO_STATUTORY_BENEFIT);
        assertThat(selection.excludedRewardLineCount()).isZero();
        assertThat(selection.selected().payableCentavos()).isEqualTo(50_000);
    }

    @Test
    void aStatutoryPreferenceIsHonouredEvenWhenTheDealPaysLess() {
        DiscountSelection selection = selector.select(input(StatutoryClaimStatus.PENDING,
                DiscountPreference.STATUTORY, List.of(line(0, 100_000, 30_000, true)),
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 30_000)),
                List.of(adjustment(CAMPAIGN, 0, 30_000))));

        assertThat(selection.selectedOption()).isEqualTo(DiscountSelectionOption.STATUTORY);
        assertThat(selection.reason()).isEqualTo(DiscountSelectionReason.CUSTOMER_SELECTED_STATUTORY);
        assertThat(selection.selected().payableCentavos()).isEqualTo(71_429);
        assertThat(selection.merchantDiscountForgoneCentavos()).isEqualTo(30_000);
        assertThat(selection.supersededApplicationIds()).containsExactly(CAMPAIGN);
    }

    @Test
    void aMerchantPreferenceIsHonouredWhenItCostsTheDinerNoMore() {
        DiscountSelection selection = selector.select(input(StatutoryClaimStatus.PENDING,
                DiscountPreference.MERCHANT, List.of(line(0, 100_000, 30_000, true)),
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 30_000)),
                List.of(adjustment(CAMPAIGN, 0, 30_000))));

        assertThat(selection.selectedOption()).isEqualTo(DiscountSelectionOption.MERCHANT);
        assertThat(selection.reason()).isEqualTo(DiscountSelectionReason.CUSTOMER_SELECTED_MERCHANT);
        assertThat(selection.selected().payableCentavos()).isEqualTo(70_000);
    }

    @Test
    void aStatutoryPreferenceIsRecordedAsTheDinersChoiceEvenWhenItIsAlsoTheLowerPayable() {
        DiscountSelection selection = selector.select(input(StatutoryClaimStatus.PENDING,
                DiscountPreference.STATUTORY, List.of(line(0, 100_000, 10_000, true)),
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 10_000)),
                List.of(adjustment(CAMPAIGN, 0, 10_000))));

        assertThat(selection.selectedOption()).isEqualTo(DiscountSelectionOption.STATUTORY);
        assertThat(selection.reason()).as("rule 3 precedes the comparison, so the record says who decided")
                .isEqualTo(DiscountSelectionReason.CUSTOMER_SELECTED_STATUTORY)
                .isNotEqualTo(DiscountSelectionReason.STATUTORY_LOWER_PAYABLE);
        assertThat(selection.selected().payableCentavos()).isEqualTo(71_429);
        assertThat(selection.merchantDiscountForgoneCentavos()).isEqualTo(10_000);
        assertThat(selection.supersededApplicationIds()).containsExactly(CAMPAIGN);
    }

    @Test
    void aMerchantPreferenceOnATiedOrderIsTheDinersChoiceAndNotTheTieRule() {
        DiscountSelection selection = selector.select(input(StatutoryClaimStatus.PENDING,
                DiscountPreference.MERCHANT, List.of(line(0, 100_000, 28_571, true)),
                List.of(application(CAMPAIGN, PromotionType.FIXED_AMOUNT, 28_571)),
                List.of(adjustment(CAMPAIGN, 0, 28_571))));

        assertThat(selection.merchantCandidate().payableCentavos())
                .isEqualTo(selection.statutoryCandidate().payableCentavos()).isEqualTo(71_429);
        assertThat(selection.selectedOption()).as("rule 4 accepts an equal payable, so nothing is refused")
                .isEqualTo(DiscountSelectionOption.MERCHANT);
        assertThat(selection.reason()).isEqualTo(DiscountSelectionReason.CUSTOMER_SELECTED_MERCHANT)
                .isNotEqualTo(DiscountSelectionReason.EQUAL_PAYABLE_STATUTORY_PREFERRED);
        assertThat(selection.statutoryBenefitForgoneCentavos()).isEqualTo(28_571);
        assertThat(selection.merchantDiscountForgoneCentavos()).isZero();
        assertThat(selection.supersededApplicationIds()).isEmpty();
    }

    @Test
    void equalPayablesSelectTheStatutoryBenefitDeterministically() {
        SelectionInput tie = verified(List.of(line(0, 100_000, 28_571, true)),
                List.of(application(CAMPAIGN, PromotionType.FIXED_AMOUNT, 28_571)),
                List.of(adjustment(CAMPAIGN, 0, 28_571)));

        DiscountSelection first = selector.select(tie);
        DiscountSelection again = selector.select(tie);

        assertThat(first.merchantCandidate().payableCentavos()).isEqualTo(71_429);
        assertThat(first.statutoryCandidate().payableCentavos()).isEqualTo(71_429);
        assertThat(first.selectedOption()).isEqualTo(DiscountSelectionOption.STATUTORY);
        assertThat(first.reason()).isEqualTo(DiscountSelectionReason.EQUAL_PAYABLE_STATUTORY_PREFERRED);
        assertThat(first.merchantDiscountForgoneCentavos()).isEqualTo(28_571);
        assertThat(again).isEqualTo(first);
    }

    // ---------------------------------------------------------------------------------- the two failures

    @Test
    void aCancelledClaimIsAProgrammingErrorAndNotARefusal() {
        SelectionInput cancelled = input(StatutoryClaimStatus.CANCELLED, DiscountPreference.BEST,
                List.of(line(0, 100_000, 0, true)), List.of(), List.of());

        assertThatThrownBy(() -> selector.select(cancelled))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(UnlawfulDiscountPreferenceException.class)
                .hasMessage("a cancelled claim has no selection");
    }

    @Test
    void aMerchantPreferenceThatPaysMoreIsRefusedWithItsOwnTypeAndBothPayables() {
        SelectionInput unlawful = input(StatutoryClaimStatus.PENDING, DiscountPreference.MERCHANT,
                List.of(line(0, 100_000, 10_000, true)),
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 10_000)),
                List.of(adjustment(CAMPAIGN, 0, 10_000)));

        UnlawfulDiscountPreferenceException refused = (UnlawfulDiscountPreferenceException)
                assertThatThrownBy(() -> selector.select(unlawful))
                        .isInstanceOf(UnlawfulDiscountPreferenceException.class)
                        .isNotInstanceOf(IllegalArgumentException.class)
                        .actual();
        assertThat(refused.merchantPayableCentavos()).isEqualTo(90_000);
        assertThat(refused.statutoryPayableCentavos()).isEqualTo(71_429);
    }

    @Test
    void anOrderTooLargeToAddUpIsRefusedRatherThanWrappedAround() {
        SelectionInput overflowingGross = verified(
                List.of(line(0, Long.MAX_VALUE, 0, false), line(1, 1, 0, false)), List.of(), List.of());
        SelectionInput overflowingMerchantDiscount = verified(
                List.of(line(0, Long.MAX_VALUE, Long.MAX_VALUE, false),
                        line(1, Long.MAX_VALUE, Long.MAX_VALUE, false)), List.of(), List.of());

        assertThatThrownBy(() -> selector.select(overflowingGross))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too large");
        assertThatThrownBy(() -> selector.select(overflowingMerchantDiscount))
                .isInstanceOf(ArithmeticException.class);
    }

    // ------------------------------------------------------------------- the three-step split (D44, §6.1)

    @ParameterizedTest(name = "{0}")
    @MethodSource("workedExamples")
    void selectReturnsExactlyWhatItReturnedBeforeTheSplitOnEveryFixture(Example example) {
        // The assertion that makes the extraction provably a refactor: every recorded amount of every fixture is
        // still the one the approved outcome names, with no selector method of its own consulted.
        DiscountSelection selection = selector.select(example.input());

        assertThat(selection.selectedOption()).isEqualTo(example.option());
        assertThat(selection.reason()).isEqualTo(example.reason());
        assertThat(selection.merchantCandidate().payableCentavos()).isEqualTo(example.merchantPayable());
        assertThat(selection.statutoryCandidate().payableCentavos()).isEqualTo(example.statutoryPayable());
        assertThat(selection.supersededApplicationIds()).isEqualTo(example.superseded());
        assertThat(selection.keptMerchantDiscountCentavos()).isEqualTo(example.keptMerchantDiscount());
        assertThat(selection.excludedRewardLineCount()).isEqualTo(example.excludedRewardLines());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("workedExamples")
    void candidatesReturnsTheSameTwoCandidatesSelectCompares(Example example) {
        SelectionInput input = example.input();
        SelectionFacts facts = new SelectionFacts(input.lines(), input.applications(), input.adjustments());

        DiscountSelection selection = selector.select(input);
        BestEligibleDiscountSelector.Candidates candidates = selector.candidates(facts, input.claimType(),
                selector.classification(facts));

        assertThat(candidates.merchant()).isEqualTo(selection.merchantCandidate());
        assertThat(candidates.statutory()).isEqualTo(selection.statutoryCandidate());
        assertThat(candidates.keptMerchantDiscountCentavos())
                .isEqualTo(selection.keptMerchantDiscountCentavos());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("workedExamples")
    void classificationReportsTheEligiblePositionsAndSupersededIdsTheSelectionAlreadyImplies(Example example) {
        SelectionInput input = example.input();
        SelectionFacts facts = new SelectionFacts(input.lines(), input.applications(), input.adjustments());

        BestEligibleDiscountSelector.Classification classification = selector.classification(facts);

        if (example.option() == DiscountSelectionOption.STATUTORY) {
            // A statutory selection publishes the same set the classification decided.
            assertThat(classification.supersededApplicationIds()).isEqualTo(example.superseded());
        } else {
            // A merchant selection forgoes nothing, so the published set is empty while the facts still name
            // whichever comparable applications the statutory candidate would have had to give up.
            assertThat(selector.select(input).supersededApplicationIds()).isEmpty();
            assertThat(classification.supersededApplicationIds())
                    .isSubsetOf(input.applications().stream()
                            .map(SelectionApplication::applicationId).toList());
        }
        assertThat(classification.excludedRewardLineCount()).isEqualTo(example.excludedRewardLines());
        // Every position it calls eligible is an eligible line the statutory candidate priced as such.
        for (int position : classification.eligiblePositions()) {
            assertThat(input.lines().get(position).statutoryDiscountEligible()).isTrue();
            assertThat(input.lines().get(position).promotionRewardLine()).isFalse();
            assertThat(input.lines().get(position).bundleLine()).isFalse();
        }
    }

    @Test
    void aSelectionWithOneKeptAndOneSupersededComparableApplicationAgreesAcrossBothPaths() {
        // The division of labour of §6.4: the partition is frozen, every peso is recomputed from the facts.
        SelectionInput input = verified(
                List.of(line(0, 100_000, 10_000, true), line(1, 50_000, 5_000, false)),
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 10_000),
                        application(OTHER_CAMPAIGN, PromotionType.FIXED_AMOUNT, 5_000)),
                List.of(adjustment(CAMPAIGN, 0, 10_000), adjustment(OTHER_CAMPAIGN, 1, 5_000)));
        SelectionFacts facts = new SelectionFacts(input.lines(), input.applications(), input.adjustments());

        DiscountSelection selection = selector.select(input);
        BestEligibleDiscountSelector.Classification classification = selector.classification(facts);
        BestEligibleDiscountSelector.Candidates candidates = selector.candidates(facts, input.claimType(),
                classification);

        // One competes with the statutory benefit and is forgone; the other lands only on a line it cannot reach.
        assertThat(classification.supersededApplicationIds()).containsExactly(CAMPAIGN);
        assertThat(selection.selectedOption()).isEqualTo(DiscountSelectionOption.STATUTORY);
        assertThat(selection.supersededApplicationIds()).containsExactly(CAMPAIGN);
        assertThat(selection.keptMerchantDiscountCentavos()).isEqualTo(5_000);
        // The kept application's footprint is reproduced from the facts rather than read off the classification.
        assertThat(candidates.keptMerchantDiscountCentavos()).isEqualTo(5_000);
        assertThat(candidates.statutory()).isEqualTo(selection.statutoryCandidate());
        assertThat(candidates.statutory().merchantDiscountCentavos()).isEqualTo(5_000);
        assertThat(candidates.statutory().eligibleGrossCentavos()).isEqualTo(100_000);
    }

    @Test
    void bothCandidatesOfANonVatRestaurantArePricedWithNoVatRemoved() {
        // H1: the selector holds its own calculator and builds both inputs, so a profile that stopped at the
        // snapshot writer would leave every claimed order of a non-VAT restaurant priced VAT-inclusive.
        List<SelectionLine> lines = List.of(line(0, 112_000, 0, true));
        SelectionInput nonVat = new SelectionInput(StatutoryClaimType.SENIOR_CITIZEN,
                StatutoryClaimStatus.VERIFIED, DiscountPreference.BEST, lines, List.of(), List.of(),
                TaxProfile.NON_VAT);
        SelectionFacts facts = new SelectionFacts(lines, List.of(), List.of());

        DiscountSelection selection = selector.select(nonVat);
        BestEligibleDiscountSelector.Candidates candidates = selector.candidates(facts,
                StatutoryClaimType.SENIOR_CITIZEN, selector.classification(facts), TaxProfile.NON_VAT);

        assertThat(selection.statutoryCandidate().vatExemptCentavos()).isZero();
        assertThat(selection.statutoryCandidate().eligibleBaseCentavos()).isEqualTo(112_000);
        assertThat(selection.statutoryCandidate().discountCentavos()).isEqualTo(22_400);
        assertThat(selection.statutoryCandidate().payableCentavos()).isEqualTo(89_600);
        assertThat(selection.merchantCandidate().payableCentavos()).isEqualTo(112_000);
        assertThat(candidates.statutory()).isEqualTo(selection.statutoryCandidate());
        assertThat(candidates.merchant()).isEqualTo(selection.merchantCandidate());
        // The same facts under the default profile keep the amounts every other case here asserts.
        assertThat(selector.candidates(facts, StatutoryClaimType.SENIOR_CITIZEN, selector.classification(facts))
                .statutory().payableCentavos()).isEqualTo(80_000);
    }

    @Test
    void aKeptComparableApplicationOnANonEligibleLineIsPricedFromTheFactsHandedIn() {
        // The mirror of RefundCalculatorTest's recomputed-half case: the same partition over smaller facts must
        // give the smaller discount, which is what makes a fully refunded line contribute zero rather than -10.
        List<SelectionLine> sold = List.of(
                new SelectionLine(0, 300, 0, TaxTreatment.VATABLE, true, false, false),
                new SelectionLine(1, 100, 10, TaxTreatment.VATABLE, false, false, false));
        List<SelectionApplication> applications =
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 10));
        SelectionFacts asSold = new SelectionFacts(sold, applications, List.of(adjustment(CAMPAIGN, 1, 10)));
        BestEligibleDiscountSelector.Classification classification = selector.classification(asSold);
        assertThat(classification.supersededApplicationIds()).isEmpty();

        // The same classification over the facts of an order whose non-eligible line is gone.
        List<SelectionLine> scaled = List.of(sold.get(0),
                new SelectionLine(1, 0, 0, TaxTreatment.VATABLE, false, false, false));
        SelectionFacts scaledFacts = new SelectionFacts(scaled,
                List.of(application(CAMPAIGN, PromotionType.PERCENTAGE, 0)),
                List.of(adjustment(CAMPAIGN, 1, 0)));

        BestEligibleDiscountSelector.Candidates candidates = selector.candidates(scaledFacts,
                StatutoryClaimType.SENIOR_CITIZEN, classification);

        assertThat(candidates.keptMerchantDiscountCentavos()).isZero();
        assertThat(candidates.statutory().merchantDiscountCentavos()).isZero();
        assertThat(candidates.statutory().grossCentavos()).isEqualTo(300);
    }

    @Test
    void theQuotePathNeedsNeitherALineIdNorAQuantityAndIsUnchanged() {
        // SelectionInput gained no accessor and no field: its own components are still the six it had.
        assertThat(SelectionInput.class.getRecordComponents())
                .extracting(java.lang.reflect.RecordComponent::getName)
                .containsExactly("claimType", "claimStatus", "preference", "lines", "applications",
                        "adjustments", "taxProfile");
        assertThat(SelectionInput.SelectionLine.class.getRecordComponents())
                .extracting(java.lang.reflect.RecordComponent::getName)
                .doesNotContain("orderItemId", "quantity");
    }

    // ------------------------------------------------------------------------------------------ helpers

    /** One approved outcome: the facts, the option, the reason and every amount the selection records. */
    private record Example(String name, SelectionInput input, DiscountSelectionOption option,
            DiscountSelectionReason reason, long merchantPayable, long statutoryPayable, long merchantForgone,
            long statutoryForgone, int excludedRewardLines, long keptMerchantDiscount,
            Set<UUID> superseded) {

        @Override
        public String toString() {
            return name;
        }
    }

    private static SelectionInput verified(List<SelectionLine> lines, List<SelectionApplication> applications,
            List<SelectionAdjustment> adjustments) {
        return input(StatutoryClaimStatus.VERIFIED, DiscountPreference.BEST, lines, applications, adjustments);
    }

    private static SelectionInput input(StatutoryClaimStatus status, DiscountPreference preference,
            List<SelectionLine> lines, List<SelectionApplication> applications,
            List<SelectionAdjustment> adjustments) {
        return new SelectionInput(StatutoryClaimType.SENIOR_CITIZEN, status, preference, lines, applications,
                adjustments);
    }

    private static SelectionLine line(int position, long gross, long merchantDiscount, boolean eligible) {
        return new SelectionLine(position, gross, merchantDiscount, TaxTreatment.VATABLE, eligible, false, false);
    }

    private static SelectionLine rewardLine(int position, long gross, long merchantDiscount, boolean eligible) {
        return new SelectionLine(position, gross, merchantDiscount, TaxTreatment.VATABLE, eligible, true, false);
    }

    private static SelectionLine bundleLine(int position, long gross, long merchantDiscount, boolean eligible) {
        return new SelectionLine(position, gross, merchantDiscount, TaxTreatment.VATABLE, eligible, false, true);
    }

    private static SelectionApplication application(UUID id, PromotionType type, long discount) {
        return new SelectionApplication(id, type, discount);
    }

    private static SelectionAdjustment adjustment(UUID id, int position, long discount) {
        return new SelectionAdjustment(id, position, discount);
    }
}
