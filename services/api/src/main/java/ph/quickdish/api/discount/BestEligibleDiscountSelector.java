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

        Map<UUID, Map<Integer, Long>> footprints = footprints(input);
        Map<Integer, Long> retainedByLine = retainedByLine(input, footprints);
        Lines classified = classify(input, retainedByLine);
        Dropped dropped = dropped(input, footprints, classified.eligiblePositions());

        StatutoryCalculation merchantCandidate = merchantCandidate(input);
        Candidate statutory = statutoryCandidate(input, classified.eligiblePositions(), retainedByLine,
                dropped.keptByLine());
        StatutoryCalculation statutoryCandidate = statutory.calculation();

        long merchantPayable = merchantCandidate.payableCentavos();
        long statutoryPayable = statutoryCandidate.payableCentavos();
        long statutoryBenefit = Math.addExact(statutoryCandidate.vatExemptCentavos(),
                statutoryCandidate.discountCentavos());
        Decision decision = decide(input, merchantPayable, statutoryPayable, statutoryBenefit);

        boolean statutorySelected = decision.selectedOption() == DiscountSelectionOption.STATUTORY;
        return new DiscountSelection(decision.selectedOption(), decision.reason(), merchantCandidate,
                statutoryCandidate, statutorySelected ? dropped.applicationIds() : Set.of(),
                statutorySelected ? dropped.discountCentavos() : 0,
                statutorySelected ? 0 : statutoryBenefit,
                classified.excludedRewardLineCount(), statutory.keptMerchantDiscountCentavos());
    }

    /** What each application took off each line. */
    private static Map<UUID, Map<Integer, Long>> footprints(SelectionInput input) {
        Map<UUID, Map<Integer, Long>> footprints = new HashMap<>();
        for (SelectionInput.SelectionAdjustment adjustment : input.adjustments()) {
            footprints.computeIfAbsent(adjustment.applicationId(), id -> new HashMap<>())
                    .merge(adjustment.linePosition(), adjustment.discountCentavos(), Math::addExact);
        }
        return footprints;
    }

    /**
     * What the retained campaigns took off each line. A Buy X Get Y, free-item or bundle campaign is never
     * superseded, so its discount stays in both candidates and the line it priced is locked.
     */
    private static Map<Integer, Long> retainedByLine(SelectionInput input,
            Map<UUID, Map<Integer, Long>> footprints) {
        Map<Integer, Long> retained = new HashMap<>();
        for (SelectionInput.SelectionApplication application : input.applications()) {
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
    private static Lines classify(SelectionInput input, Map<Integer, Long> retainedByLine) {
        Set<Integer> eligible = new LinkedHashSet<>();
        int excludedRewardLineCount = 0;
        for (SelectionInput.SelectionLine line : input.lines()) {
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
     * The comparable applications the statutory candidate forgoes, and what the ones it keeps took off each line.
     * The footprint is measured over the candidate eligible set, not over the raw eligibility flag: a campaign
     * whose discount landed only on lines the statutory benefit cannot reach competes with nothing, so it is kept.
     */
    private static Dropped dropped(SelectionInput input, Map<UUID, Map<Integer, Long>> footprints,
            Set<Integer> eligiblePositions) {
        Set<UUID> droppedIds = new LinkedHashSet<>();
        Map<Integer, Long> keptByLine = new HashMap<>();
        long droppedDiscount = 0;
        for (SelectionInput.SelectionApplication application : input.applications()) {
            if (!comparable(application)) {
                continue;
            }
            Map<Integer, Long> footprint = footprint(footprints, application);
            long eligibleFootprint = 0;
            for (Map.Entry<Integer, Long> line : footprint.entrySet()) {
                if (eligiblePositions.contains(line.getKey())) {
                    eligibleFootprint = Math.addExact(eligibleFootprint, line.getValue());
                }
            }
            if (eligibleFootprint > 0) {
                droppedIds.add(application.applicationId());
                droppedDiscount = Math.addExact(droppedDiscount, application.discountCentavos());
            } else {
                footprint.forEach((position, discount) -> keptByLine.merge(position, discount, Math::addExact));
            }
        }
        return new Dropped(droppedIds, keptByLine, droppedDiscount);
    }

    /** The order as it was sold: every merchant promotion granted and no statutory benefit at all. */
    private StatutoryCalculation merchantCandidate(SelectionInput input) {
        List<StatutoryCalculationInput.Line> lines = new ArrayList<>(input.lines().size());
        long merchantDiscount = 0;
        for (SelectionInput.SelectionLine line : input.lines()) {
            merchantDiscount = Math.addExact(merchantDiscount, line.merchantDiscountCentavos());
            lines.add(new StatutoryCalculationInput.Line(
                    Math.subtractExact(line.lineTotalCentavos(), line.merchantDiscountCentavos()),
                    line.taxTreatment(), line.statutoryDiscountEligible()));
        }
        return calculator.calculate(new StatutoryCalculationInput(null, lines))
                .withMerchantDiscount(merchantDiscount);
    }

    /**
     * The statutory benefit on the undiscounted eligible amount, keeping the retained and kept merchant discounts
     * and forgoing the dropped ones. Every centavo it keeps sits on a line outside the eligible set.
     */
    private Candidate statutoryCandidate(SelectionInput input, Set<Integer> eligiblePositions,
            Map<Integer, Long> retainedByLine, Map<Integer, Long> keptByLine) {
        List<StatutoryCalculationInput.Line> lines = new ArrayList<>(input.lines().size());
        long keptMerchantDiscount = 0;
        for (SelectionInput.SelectionLine line : input.lines()) {
            long kept = Math.addExact(retainedByLine.getOrDefault(line.position(), 0L),
                    keptByLine.getOrDefault(line.position(), 0L));
            keptMerchantDiscount = Math.addExact(keptMerchantDiscount, kept);
            lines.add(new StatutoryCalculationInput.Line(
                    Math.subtractExact(line.lineTotalCentavos(), kept), line.taxTreatment(),
                    eligiblePositions.contains(line.position())));
        }
        StatutoryCalculation calculation = calculator.calculate(
                        new StatutoryCalculationInput(input.claimType(), lines))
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

    /** The comparable applications the statutory candidate forgoes, and what the kept ones took off each line. */
    private record Dropped(Set<UUID> applicationIds, Map<Integer, Long> keptByLine, long discountCentavos) {
    }

    /** One candidate calculation and the merchant discount it keeps. */
    private record Candidate(StatutoryCalculation calculation, long keptMerchantDiscountCentavos) {
    }

    /** Which option one rule selected, and the reason it records. */
    private record Decision(DiscountSelectionOption selectedOption, DiscountSelectionReason reason) {
    }
}
