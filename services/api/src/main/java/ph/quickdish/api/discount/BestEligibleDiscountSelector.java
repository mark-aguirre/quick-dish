package ph.quickdish.api.discount;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;

/**
 * Chooses between the two lawful outcomes of one claimed order: the merchant promotions it was sold with, or the
 * statutory Senior Citizen/PWD benefit on the same eligible amount. The two are alternatives per eligible line and
 * are never stacked, so the selector derives both candidates from the order's stored rows, compares their payables
 * and returns the lower one with the reason it was chosen.
 *
 * <p>The work is split into three steps so that a refund can hold the eligibility rules still while the amounts
 * move: {@link #classification(SelectionFacts)} decides which lines the statutory benefit may reach and which
 * comparable applications it forgoes, {@link #candidates(SelectionFacts, StatutoryClaimType, Classification)}
 * prices both outcomes under a classification the caller fixes, and the private decision rules pick one.
 * {@link #select(SelectionInput)} runs all three on the order as it was sold, which is what it always did.
 *
 * <p>It is pure: it performs no I/O, holds no mutable state and does all its arithmetic in whole centavos with
 * {@link Math#addExact(long, long)} and {@link Math#subtractExact(long, long)}. The statutory arithmetic itself is
 * delegated to the unmodified {@link StatutoryDiscountCalculator}, which it holds the way
 * {@link StatutoryDiscountService} does. It is a bean only so that it can be constructor-injected by the services
 * that need it, and is never instantiated in production code.
 */
@Component
public final class BestEligibleDiscountSelector {

    private final StatutoryDiscountCalculator calculator = new StatutoryDiscountCalculator();

    /**
     * @throws IllegalArgumentException when the claim was cancelled, which no production path does: a cancelled
     *         claim has no calculation and therefore no selection
     * @throws UnlawfulDiscountPreferenceException when the claimant asked to keep a merchant promotion that costs
     *         them more than the statutory benefit
     */
    public DiscountSelection select(SelectionInput input) {
        Objects.requireNonNull(input, "input");
        if (input.claimStatus() == StatutoryClaimStatus.CANCELLED) {
            throw new IllegalArgumentException("a cancelled claim has no selection");
        }

        SelectionFacts facts = new SelectionFacts(input.lines(), input.applications(), input.adjustments());
        Classification classification = classification(facts);
        Candidates candidates = candidates(facts, input.claimType(), classification, input.taxProfile());

        long merchantPayable = candidates.merchant().payableCentavos();
        long statutoryPayable = candidates.statutory().payableCentavos();
        long statutoryBenefit = candidates.statutoryBenefitCentavos();
        Decision decision = decide(input, merchantPayable, statutoryPayable, statutoryBenefit);

        boolean statutorySelected = decision.selectedOption() == DiscountSelectionOption.STATUTORY;
        return new DiscountSelection(decision.selectedOption(), decision.reason(), candidates.merchant(),
                candidates.statutory(),
                statutorySelected ? classification.supersededApplicationIds() : Set.of(),
                statutorySelected ? classification.supersededDiscountCentavos() : 0,
                statutorySelected ? 0 : statutoryBenefit,
                classification.excludedRewardLineCount(), candidates.keptMerchantDiscountCentavos());
    }

    /**
     * Which lines the statutory benefit may reach, and which comparable applications it forgoes. Pure.
     *
     * <p>A refund computes this once, from the facts of the order as it was charged, and passes the same value
     * into every scaled evaluation: the eligible set and the superseded set are what the diner was charged under
     * and never move as lines are refunded.
     */
    public Classification classification(SelectionFacts facts) {
        Objects.requireNonNull(facts, "facts");
        Map<UUID, Map<Integer, Long>> footprints = footprints(facts);
        Lines classified = classify(facts, retainedByLine(facts, footprints));
        Superseded superseded = superseded(facts, footprints, classified.eligiblePositions());
        return new Classification(classified.eligiblePositions(), superseded.applicationIds(),
                superseded.discountCentavos(), classified.excludedRewardLineCount());
    }

    /**
     * Both candidates for one input, evaluated under a classification the caller fixes. Pure.
     *
     * <p>Every amount is recomputed from {@code facts}: the footprints, the retained discounts and the discounts
     * the kept comparable applications took off each line. Only the frozen sets and counts come from
     * {@code classification}, and no amount is ever read from it. A frozen <em>amount</em> would price a fully
     * refunded line at a negative gross, while a recomputed partition would hand back a merchant discount the
     * sale forgot (D44).
     *
     * @param claimType null for an order with no claim at all, which is priced by the merchant candidate
     */
    public Candidates candidates(SelectionFacts facts, StatutoryClaimType claimType,
            Classification classification) {
        return candidates(facts, claimType, classification, TaxProfile.VAT_REGISTERED);
    }

    /**
     * The same two candidates under a stated tax profile. A non-VAT restaurant's prices carry no VAT, so neither
     * candidate removes any: without the profile here, every claimed order and every refund of one would still be
     * priced as if the menu were VAT-inclusive.
     */
    public Candidates candidates(SelectionFacts facts, StatutoryClaimType claimType,
            Classification classification, TaxProfile taxProfile) {
        Objects.requireNonNull(facts, "facts");
        Objects.requireNonNull(classification, "classification");
        TaxProfile profile = taxProfile == null ? TaxProfile.VAT_REGISTERED : taxProfile;
        Map<UUID, Map<Integer, Long>> footprints = footprints(facts);
        Map<Integer, Long> retainedByLine = retainedByLine(facts, footprints);
        Map<Integer, Long> keptByLine = keptByLine(facts, footprints,
                classification.supersededApplicationIds());

        StatutoryCalculation merchantCandidate = merchantCandidate(facts, profile);
        Candidate statutory = statutoryCandidate(facts, claimType, classification.eligiblePositions(),
                retainedByLine, keptByLine, profile);
        long statutoryBenefit = Math.addExact(statutory.calculation().vatExemptCentavos(),
                statutory.calculation().discountCentavos());
        return new Candidates(merchantCandidate, statutory.calculation(), statutoryBenefit,
                statutory.keptMerchantDiscountCentavos());
    }

    /**
     * The frozen half of one order's pricing: which lines the statutory benefit may reach, and which comparable
     * applications it replaces.
     *
     * @param supersededDiscountCentavos what the superseded applications took off the order, carried for
     *        {@code select}'s own return value and never used in the arithmetic
     */
    public record Classification(Set<Integer> eligiblePositions, Set<UUID> supersededApplicationIds,
            long supersededDiscountCentavos, int excludedRewardLineCount) {

        public Classification {
            eligiblePositions = Set.copyOf(eligiblePositions);
            supersededApplicationIds = Set.copyOf(supersededApplicationIds);
        }
    }

    /** Both lawful prices of one input, with neither chosen. */
    public record Candidates(StatutoryCalculation merchant, StatutoryCalculation statutory,
            long statutoryBenefitCentavos, long keptMerchantDiscountCentavos) {

        public Candidates {
            Objects.requireNonNull(merchant, "merchant");
            Objects.requireNonNull(statutory, "statutory");
        }
    }

    /** What each application took off each line. */
    private static Map<UUID, Map<Integer, Long>> footprints(SelectionFacts facts) {
        Map<UUID, Map<Integer, Long>> footprints = new HashMap<>();
        for (SelectionInput.SelectionAdjustment adjustment : facts.adjustments()) {
            footprints.computeIfAbsent(adjustment.applicationId(), id -> new HashMap<>())
                    .merge(adjustment.linePosition(), adjustment.discountCentavos(), Math::addExact);
        }
        return footprints;
    }

    /**
     * What the retained campaigns took off each line. A Buy X Get Y, free-item or bundle campaign is never
     * superseded, so its discount stays in both candidates and the line it priced is locked.
     */
    private static Map<Integer, Long> retainedByLine(SelectionFacts facts,
            Map<UUID, Map<Integer, Long>> footprints) {
        Map<Integer, Long> retained = new HashMap<>();
        for (SelectionInput.SelectionApplication application : facts.applications()) {
            if (comparable(application)) {
                continue;
            }
            footprint(footprints, application)
                    .forEach((position, discount) -> retained.merge(position, discount, Math::addExact));
        }
        return retained;
    }

    /**
     * The candidate eligible set and the eligible lines a retained campaign put out of the statutory benefit's
     * reach. A line is promotion-locked when a retained campaign discounted it, a campaign added it, or it belongs
     * to a bundle instance.
     */
    private static Lines classify(SelectionFacts facts, Map<Integer, Long> retainedByLine) {
        Set<Integer> eligible = new LinkedHashSet<>();
        int excludedRewardLineCount = 0;
        for (SelectionInput.SelectionLine line : facts.lines()) {
            boolean promotionLocked = retainedByLine.getOrDefault(line.position(), 0L) > 0
                    || line.promotionRewardLine() || line.bundleLine();
            if (!line.statutoryDiscountEligible()) {
                continue;
            }
            if (promotionLocked) {
                excludedRewardLineCount++;
            } else {
                eligible.add(line.position());
            }
        }
        return new Lines(eligible, excludedRewardLineCount);
    }

    /**
     * The comparable applications the statutory candidate forgoes, and what they took off the order. The footprint
     * is measured over the candidate eligible set, not over the raw eligibility flag: a campaign whose discount
     * landed only on lines the statutory benefit cannot reach competes with nothing, so it is kept.
     */
    private static Superseded superseded(SelectionFacts facts, Map<UUID, Map<Integer, Long>> footprints,
            Set<Integer> eligiblePositions) {
        Set<UUID> supersededIds = new LinkedHashSet<>();
        long supersededDiscount = 0;
        for (SelectionInput.SelectionApplication application : facts.applications()) {
            if (!comparable(application)) {
                continue;
            }
            long eligibleFootprint = 0;
            for (Map.Entry<Integer, Long> line : footprint(footprints, application).entrySet()) {
                if (eligiblePositions.contains(line.getKey())) {
                    eligibleFootprint = Math.addExact(eligibleFootprint, line.getValue());
                }
            }
            if (eligibleFootprint > 0) {
                supersededIds.add(application.applicationId());
                supersededDiscount = Math.addExact(supersededDiscount, application.discountCentavos());
            }
        }
        return new Superseded(supersededIds, supersededDiscount);
    }

    /**
     * What the comparable applications the statutory candidate keeps took off each line, measured over the facts
     * handed in and partitioned by the frozen superseded set.
     */
    private static Map<Integer, Long> keptByLine(SelectionFacts facts, Map<UUID, Map<Integer, Long>> footprints,
            Set<UUID> supersededApplicationIds) {
        Map<Integer, Long> kept = new HashMap<>();
        for (SelectionInput.SelectionApplication application : facts.applications()) {
            if (!comparable(application) || supersededApplicationIds.contains(application.applicationId())) {
                continue;
            }
            footprint(footprints, application)
                    .forEach((position, discount) -> kept.merge(position, discount, Math::addExact));
        }
        return kept;
    }

    /** The order as it was sold: every merchant promotion granted and no statutory benefit at all. */
    private StatutoryCalculation merchantCandidate(SelectionFacts facts, TaxProfile profile) {
        List<StatutoryCalculationInput.Line> lines = new ArrayList<>(facts.lines().size());
        long merchantDiscount = 0;
        for (SelectionInput.SelectionLine line : facts.lines()) {
            merchantDiscount = Math.addExact(merchantDiscount, line.merchantDiscountCentavos());
            lines.add(new StatutoryCalculationInput.Line(
                    Math.subtractExact(line.lineTotalCentavos(), line.merchantDiscountCentavos()),
                    line.taxTreatment(), line.statutoryDiscountEligible()));
        }
        return calculator.calculate(new StatutoryCalculationInput(null, lines, profile))
                .withMerchantDiscount(merchantDiscount);
    }

    /**
     * The statutory benefit on the undiscounted eligible amount, keeping the retained and kept merchant discounts
     * and forgoing the superseded ones. Every centavo it keeps sits on a line outside the eligible set.
     */
    private Candidate statutoryCandidate(SelectionFacts facts, StatutoryClaimType claimType,
            Set<Integer> eligiblePositions, Map<Integer, Long> retainedByLine, Map<Integer, Long> keptByLine,
            TaxProfile profile) {
        List<StatutoryCalculationInput.Line> lines = new ArrayList<>(facts.lines().size());
        long keptMerchantDiscount = 0;
        for (SelectionInput.SelectionLine line : facts.lines()) {
            long kept = Math.addExact(retainedByLine.getOrDefault(line.position(), 0L),
                    keptByLine.getOrDefault(line.position(), 0L));
            keptMerchantDiscount = Math.addExact(keptMerchantDiscount, kept);
            lines.add(new StatutoryCalculationInput.Line(
                    Math.subtractExact(line.lineTotalCentavos(), kept), line.taxTreatment(),
                    eligiblePositions.contains(line.position())));
        }
        StatutoryCalculation calculation = calculator
                .calculate(new StatutoryCalculationInput(claimType, lines, profile))
                .withMerchantDiscount(keptMerchantDiscount);
        return new Candidate(calculation, keptMerchantDiscount);
    }

    /** The approved rules, in order; the first one that matches decides. */
    private static Decision decide(SelectionInput input, long merchantPayable, long statutoryPayable,
            long statutoryBenefit) {
        if (input.claimStatus() == StatutoryClaimStatus.REJECTED) {
            return new Decision(DiscountSelectionOption.MERCHANT, DiscountSelectionReason.CLAIM_REJECTED);
        }
        if (statutoryBenefit == 0) {
            return new Decision(DiscountSelectionOption.MERCHANT, DiscountSelectionReason.NO_STATUTORY_BENEFIT);
        }
        if (input.preference() == DiscountPreference.STATUTORY) {
            return new Decision(DiscountSelectionOption.STATUTORY,
                    DiscountSelectionReason.CUSTOMER_SELECTED_STATUTORY);
        }
        if (input.preference() == DiscountPreference.MERCHANT) {
            if (merchantPayable > statutoryPayable) {
                throw new UnlawfulDiscountPreferenceException(merchantPayable, statutoryPayable);
            }
            return new Decision(DiscountSelectionOption.MERCHANT,
                    DiscountSelectionReason.CUSTOMER_SELECTED_MERCHANT);
        }
        if (merchantPayable < statutoryPayable) {
            return new Decision(DiscountSelectionOption.MERCHANT, DiscountSelectionReason.MERCHANT_LOWER_PAYABLE);
        }
        if (statutoryPayable < merchantPayable) {
            return new Decision(DiscountSelectionOption.STATUTORY, DiscountSelectionReason.STATUTORY_LOWER_PAYABLE);
        }
        return new Decision(DiscountSelectionOption.STATUTORY,
                DiscountSelectionReason.EQUAL_PAYABLE_STATUTORY_PREFERRED);
    }

    private static boolean comparable(SelectionInput.SelectionApplication application) {
        return application.promotionType() == PromotionType.PERCENTAGE
                || application.promotionType() == PromotionType.FIXED_AMOUNT;
    }

    private static Map<Integer, Long> footprint(Map<UUID, Map<Integer, Long>> footprints,
            SelectionInput.SelectionApplication application) {
        return footprints.getOrDefault(application.applicationId(), Map.of());
    }

    /** The lines the statutory candidate may grant a benefit on, and the eligible lines it cannot reach. */
    private record Lines(Set<Integer> eligiblePositions, int excludedRewardLineCount) {
    }

    /** The comparable applications the statutory candidate forgoes, and what they took off the order. */
    private record Superseded(Set<UUID> applicationIds, long discountCentavos) {
    }

    /** One candidate calculation and the merchant discount it keeps. */
    private record Candidate(StatutoryCalculation calculation, long keptMerchantDiscountCentavos) {
    }

    /** Which option one rule selected, and the reason it records. */
    private record Decision(DiscountSelectionOption selectedOption, DiscountSelectionReason reason) {
    }
}
