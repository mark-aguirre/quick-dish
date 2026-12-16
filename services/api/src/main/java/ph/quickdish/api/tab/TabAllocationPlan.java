package ph.quickdish.api.tab;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.catalog.TaxTreatment;

/**
 * Which part of which line each share of a plan pays for, computed before anything is written. It is pure: the
 * store reads the rounds, this turns them into shares, and the service writes the rows.
 *
 * <p>The four modes differ only in the weights:
 * <ul>
 *   <li><strong>Whole bill</strong>: one share, weight one on every line.</li>
 *   <li><strong>Even</strong>: every line's amount is split across N shares by cumulative allocation, so each
 *       share holds a 1/N portion of <em>every</em> line with that line's tax treatment and eligibility
 *       preserved. That is deliberate and is what makes a claim on an even split lawful: BIR's rule for group
 *       dining where individual consumption cannot be determined is the bill divided by the number of diners, and
 *       an even split is exactly that situation stated by the diners themselves.</li>
 *   <li><strong>Items</strong>: whole units are assigned to shares, and a line's unit value must divide exactly.</li>
 *   <li><strong>Seats</strong>: the same assignment, derived from each round's chair. Two rounds from one chair
 *       fold into that seat's share, because it is one diner ordering twice, and a chair with no rounds gets no
 *       share at all rather than a share of nothing.</li>
 * </ul>
 */
final class TabAllocationPlan {

    private TabAllocationPlan() {
    }

    /**
     * One share's frozen allocation.
     *
     * @param chairId set for a seat split, null otherwise
     * @param lines the parts of the rounds' lines this share pays for; never empty
     */
    record Share(int shareIndex, String label, UUID chairId, String chairLabel, List<Line> lines) {

        Share {
            lines = List.copyOf(lines);
        }

        /** What the statutory layer works from: this share's gross less the promotion it kept. */
        long netCentavos() {
            long net = 0;
            for (Line line : lines) {
                net = Math.addExact(net, line.netCentavos());
            }
            return net;
        }

        long grossCentavos() {
            long gross = 0;
            for (Line line : lines) {
                gross = Math.addExact(gross, line.grossCentavos());
            }
            return gross;
        }

        long merchantDiscountCentavos() {
            long discount = 0;
            for (Line line : lines) {
                discount = Math.addExact(discount, line.merchantDiscountCentavos());
            }
            return discount;
        }
    }

    /**
     * One share's part of one round's line.
     *
     * @param quantity whole units for an items or seats split, null for a portion
     */
    record Line(UUID orderId, UUID orderItemId, int position, Integer quantity, long grossCentavos,
            long merchantDiscountCentavos, TaxTreatment taxTreatment, boolean statutoryDiscountEligible,
            boolean rewardLine, boolean bundleLine) {

        long netCentavos() {
            return Math.subtractExact(grossCentavos, merchantDiscountCentavos);
        }
    }

    /** One assignment the diners made: whole units of one line to one share. */
    record Assignment(UUID orderId, UUID orderItemId, int quantity, int shareIndex) {
    }

    /** The whole bill as one share. */
    static List<Share> fullBill(List<TabStore.RoundLine> roundLines) {
        List<Line> lines = new ArrayList<>(roundLines.size());
        for (TabStore.RoundLine line : roundLines) {
            lines.add(portion(line, line.lineTotalCentavos(), line.merchantDiscountCentavos()));
        }
        return List.of(new Share(0, "Whole bill", null, null, lines));
    }

    /**
     * N equal shares, each holding a cumulative portion of every line. The portions of one line telescope, so they
     * sum to that line exactly and no centavo is created or lost.
     */
    static List<Share> evenly(List<TabStore.RoundLine> roundLines, int shareCount) {
        List<List<Line>> byShare = new ArrayList<>(shareCount);
        for (int index = 0; index < shareCount; index++) {
            byShare.add(new ArrayList<>());
        }
        for (TabStore.RoundLine line : roundLines) {
            List<Long> grossParts = TabAllocation.even(line.lineTotalCentavos(), shareCount);
            List<Long> discountParts = TabAllocation.even(line.merchantDiscountCentavos(), shareCount);
            for (int index = 0; index < shareCount; index++) {
                long gross = grossParts.get(index);
                long discount = discountParts.get(index);
                if (gross == 0 && discount == 0) {
                    continue;
                }
                byShare.get(index).add(portion(line, gross, discount));
            }
        }
        List<Share> shares = new ArrayList<>(shareCount);
        for (int index = 0; index < shareCount; index++) {
            shares.add(new Share(index, "Share %d of %d".formatted(index + 1, shareCount), null, null,
                    byShare.get(index)));
        }
        return List.copyOf(shares);
    }

    /**
     * Whole units assigned to shares. The caller has already checked that the quantities of each line sum to that
     * line's live quantity, so every unit is paid for exactly once.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409 refund-calculation-unavailable} when a
     *         stored line total is not a whole multiple of its quantity, so its units cannot be priced
     */
    static List<Share> byItems(List<TabStore.RoundLine> roundLines, List<Assignment> assignments, int shareCount) {
        Map<UUID, TabStore.RoundLine> byItem = new LinkedHashMap<>();
        roundLines.forEach(line -> byItem.put(line.orderItemId(), line));
        List<List<Line>> byShare = new ArrayList<>(shareCount);
        for (int index = 0; index < shareCount; index++) {
            byShare.add(new ArrayList<>());
        }
        for (Assignment assignment : assignments) {
            TabStore.RoundLine line = Objects.requireNonNull(byItem.get(assignment.orderItemId()),
                    "an assignment names a line the tab does not have");
            long gross = ph.quickdish.api.discount.RefundCalculator.lineGrossCentavos(line.lineTotalCentavos(),
                    line.quantity(), assignment.quantity());
            long discount = ph.quickdish.api.discount.RefundCalculator.allocate(line.merchantDiscountCentavos(),
                    assignment.quantity(), line.quantity());
            byShare.get(assignment.shareIndex()).add(new Line(line.orderId(), line.orderItemId(), line.position(),
                    assignment.quantity(), gross, discount, line.taxTreatment(),
                    line.statutoryDiscountEligible(), line.rewardLine(), line.bundleLine()));
        }
        reconcileDiscounts(roundLines, byShare);
        List<Share> shares = new ArrayList<>(shareCount);
        for (int index = 0; index < shareCount; index++) {
            shares.add(new Share(index, "Share %d of %d".formatted(index + 1, shareCount), null, null,
                    byShare.get(index)));
        }
        return List.copyOf(shares);
    }

    /** The same assignment labelled by the chair each share belongs to. */
    static List<Share> withChairs(List<Share> shares, List<UUID> chairIds, List<String> chairLabels) {
        List<Share> labelled = new ArrayList<>(shares.size());
        for (Share share : shares) {
            labelled.add(new Share(share.shareIndex(), chairLabels.get(share.shareIndex()),
                    chairIds.get(share.shareIndex()), chairLabels.get(share.shareIndex()), share.lines()));
        }
        return List.copyOf(labelled);
    }

    /**
     * Brings each line's allocated discounts back to exactly what that line carried. One line can be split between
     * several shares, each rounded on its own, and the roundings can together keep more or less than the line did;
     * the surplus or shortfall is at most half a centavo per share and is settled against the largest part first,
     * so the result is deterministic and the shares still sum to the round exactly.
     */
    private static void reconcileDiscounts(List<TabStore.RoundLine> roundLines, List<List<Line>> byShare) {
        for (TabStore.RoundLine line : roundLines) {
            long allocated = 0;
            List<int[]> positions = new ArrayList<>();
            for (int share = 0; share < byShare.size(); share++) {
                List<Line> lines = byShare.get(share);
                for (int index = 0; index < lines.size(); index++) {
                    if (lines.get(index).orderItemId().equals(line.orderItemId())) {
                        allocated = Math.addExact(allocated, lines.get(index).merchantDiscountCentavos());
                        positions.add(new int[] {share, index});
                    }
                }
            }
            long difference = Math.subtractExact(allocated, line.merchantDiscountCentavos());
            if (difference == 0 || positions.isEmpty()) {
                continue;
            }
            positions.sort((left, right) -> Long.compare(
                    byShare.get(right[0]).get(right[1]).merchantDiscountCentavos(),
                    byShare.get(left[0]).get(left[1]).merchantDiscountCentavos()));
            for (int[] position : positions) {
                if (difference == 0) {
                    break;
                }
                Line current = byShare.get(position[0]).get(position[1]);
                long moved = difference > 0 ? -Math.min(difference, current.merchantDiscountCentavos())
                        : Math.min(-difference, Math.subtractExact(current.grossCentavos(),
                                current.merchantDiscountCentavos()));
                if (moved == 0) {
                    continue;
                }
                byShare.get(position[0]).set(position[1], new Line(current.orderId(), current.orderItemId(),
                        current.position(), current.quantity(),
                        current.grossCentavos(), Math.addExact(current.merchantDiscountCentavos(), moved),
                        current.taxTreatment(), current.statutoryDiscountEligible(), current.rewardLine(),
                        current.bundleLine()));
                difference = Math.addExact(difference, moved);
            }
            if (difference != 0) {
                throw new IllegalStateException("A line's allocated discounts do not sum to what it carried");
            }
        }
    }

    private static Line portion(TabStore.RoundLine line, long grossCentavos, long merchantDiscountCentavos) {
        return new Line(line.orderId(), line.orderItemId(), line.position(), null, grossCentavos,
                merchantDiscountCentavos, line.taxTreatment(), line.statutoryDiscountEligible(),
                line.rewardLine(), line.bundleLine());
    }
}
