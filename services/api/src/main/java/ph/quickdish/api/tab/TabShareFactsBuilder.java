package ph.quickdish.api.tab;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ph.quickdish.api.discount.RefundCalculator;
import ph.quickdish.api.discount.SelectionFacts;
import ph.quickdish.api.discount.SelectionInput;

/**
 * Builds the facts a claimed share is priced from: one selection line per allocation row, plus the rounds' own
 * merchant promotion applications and adjustments scaled onto this share's weights.
 *
 * <p>It exists because a claimed share must be priced through the same best-eligible selection a claimed order is:
 * the restaurant's promotion and the statutory benefit on one eligible amount are alternatives, never a stack.
 * Pricing a claimant's share from its <em>net</em> lines — lines already reduced by the round's promotion — and
 * then running the statutory engine over them would give that diner both, which is the one outcome the discount
 * compliance rules exist to make unrepresentable. So the merchant candidate has to be the promotion this diner
 * actually received, which is what the scaling produces.
 *
 * <p>The scaling is exact per line: each application's part of a line is allocated from that line's share of the
 * round's discount by one cumulative allocation, and the parts are then brought to exactly the discount the
 * allocation row carries, so the candidate's arithmetic agrees with the row it was built from to the centavo.
 */
final class TabShareFactsBuilder {

    private TabShareFactsBuilder() {
    }

    /**
     * @param footprints what each application took off each line of each round, as the rounds recorded it
     */
    static SelectionFacts facts(TabAllocationPlan.Share share, List<TabStore.Footprint> footprints) {
        Map<UUID, List<TabStore.Footprint>> byItem = new LinkedHashMap<>();
        for (TabStore.Footprint footprint : footprints) {
            byItem.computeIfAbsent(footprint.orderItemId(), id -> new ArrayList<>()).add(footprint);
        }

        List<SelectionInput.SelectionLine> lines = new ArrayList<>(share.lines().size());
        List<SelectionInput.SelectionAdjustment> adjustments = new ArrayList<>();
        Map<UUID, Long> discountByApplication = new LinkedHashMap<>();
        Map<UUID, ph.quickdish.api.promotion.PromotionDefinition.PromotionType> typeByApplication =
                new LinkedHashMap<>();

        for (int position = 0; position < share.lines().size(); position++) {
            TabAllocationPlan.Line line = share.lines().get(position);
            lines.add(new SelectionInput.SelectionLine(position, line.grossCentavos(),
                    line.merchantDiscountCentavos(), line.taxTreatment(), line.statutoryDiscountEligible(),
                    line.rewardLine(), line.bundleLine()));

            List<TabStore.Footprint> onThisLine = byItem.getOrDefault(line.orderItemId(), List.of());
            if (onThisLine.isEmpty() || line.merchantDiscountCentavos() == 0) {
                continue;
            }
            long[] weights = new long[onThisLine.size()];
            for (int index = 0; index < onThisLine.size(); index++) {
                weights[index] = onThisLine.get(index).discountCentavos();
                typeByApplication.putIfAbsent(onThisLine.get(index).applicationId(),
                        onThisLine.get(index).promotionType());
            }
            List<Long> parts = TabAllocation.weighted(line.merchantDiscountCentavos(), weights);
            for (int index = 0; index < onThisLine.size(); index++) {
                long part = parts.get(index);
                if (part == 0) {
                    continue;
                }
                UUID applicationId = onThisLine.get(index).applicationId();
                adjustments.add(new SelectionInput.SelectionAdjustment(applicationId, position, part));
                discountByApplication.merge(applicationId, part, Math::addExact);
            }
        }

        List<SelectionInput.SelectionApplication> applications = new ArrayList<>(discountByApplication.size());
        discountByApplication.forEach((applicationId, discount) -> applications.add(
                new SelectionInput.SelectionApplication(applicationId, typeByApplication.get(applicationId),
                        discount)));
        return new SelectionFacts(lines, applications, adjustments);
    }

    /**
     * One share's lines in the shape the statutory calculator takes, with the merchant promotion already
     * deducted. This is the unclaimed path: no selection is made, because there is nothing to choose between.
     */
    static List<ph.quickdish.api.discount.StatutoryCalculationInput.Line> netLines(TabAllocationPlan.Share share) {
        List<ph.quickdish.api.discount.StatutoryCalculationInput.Line> lines =
                new ArrayList<>(share.lines().size());
        for (TabAllocationPlan.Line line : share.lines()) {
            lines.add(new ph.quickdish.api.discount.StatutoryCalculationInput.Line(line.netCentavos(),
                    line.taxTreatment(), line.statutoryDiscountEligible()));
        }
        return List.copyOf(lines);
    }

    /** What one share pays of one round's line, as a proportion of that line, for a scaled amount. */
    static long scaled(long amountCentavos, long sharePortionCentavos, long lineTotalCentavos) {
        return lineTotalCentavos == 0 ? 0
                : RefundCalculator.allocate(amountCentavos, sharePortionCentavos, lineTotalCentavos);
    }
}
