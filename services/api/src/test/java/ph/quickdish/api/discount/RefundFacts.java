package ph.quickdish.api.discount;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;

/**
 * Builds the priced facts of one order the way {@code StatutoryDiscountService.orderFacts} reads them from the
 * database, so a calculator test states an order rather than a query result. Line positions are assigned in the
 * order lines are added, and the stored line id of a position is derived from it, so a test can name a line by its
 * position and still address it the way a refund does.
 */
final class RefundFacts {

    private final List<SelectionInput.SelectionLine> lines = new ArrayList<>();
    private final List<SelectionInput.SelectionApplication> applications = new ArrayList<>();
    private final List<SelectionInput.SelectionAdjustment> adjustments = new ArrayList<>();
    private final Map<Integer, UUID> orderItemIdByPosition = new LinkedHashMap<>();
    private final Map<Integer, Integer> quantityByPosition = new LinkedHashMap<>();

    static RefundFacts order() {
        return new RefundFacts();
    }

    /** The deterministic {@code order_items.id} of one line position, so a test can address it. */
    static UUID lineId(int position) {
        return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(position));
    }

    /** The deterministic application id of one campaign, so an adjustment can name it. */
    static UUID applicationId(int ordinal) {
        return UUID.fromString("aaaaaaaa-0000-4000-8000-%012d".formatted(ordinal));
    }

    /** A VATable, statutory-eligible line of {@code quantity} units whose catalog gross is {@code lineTotal}. */
    RefundFacts line(int quantity, long lineTotalCentavos) {
        return line(quantity, lineTotalCentavos, TaxTreatment.VATABLE, true, false, false);
    }

    RefundFacts line(int quantity, long lineTotalCentavos, TaxTreatment taxTreatment, boolean eligible) {
        return line(quantity, lineTotalCentavos, taxTreatment, eligible, false, false);
    }

    RefundFacts rewardLine(int quantity, long lineTotalCentavos) {
        return line(quantity, lineTotalCentavos, TaxTreatment.VATABLE, true, true, false);
    }

    RefundFacts bundleLine(int quantity, long lineTotalCentavos) {
        return line(quantity, lineTotalCentavos, TaxTreatment.VATABLE, true, false, true);
    }

    RefundFacts line(int quantity, long lineTotalCentavos, TaxTreatment taxTreatment, boolean eligible,
            boolean rewardLine, boolean bundleLine) {
        int position = lines.size();
        lines.add(new SelectionInput.SelectionLine(position, lineTotalCentavos, 0, taxTreatment, eligible,
                rewardLine, bundleLine));
        orderItemIdByPosition.put(position, lineId(position));
        quantityByPosition.put(position, quantity);
        return this;
    }

    /** One campaign application, with what it took off each named line position. */
    RefundFacts application(int ordinal, PromotionType type, Map<Integer, Long> byLinePosition) {
        long total = 0;
        for (Map.Entry<Integer, Long> entry : byLinePosition.entrySet()) {
            adjustments.add(new SelectionInput.SelectionAdjustment(applicationId(ordinal), entry.getKey(),
                    entry.getValue()));
            total = Math.addExact(total, entry.getValue());
        }
        applications.add(new SelectionInput.SelectionApplication(applicationId(ordinal), type, total));
        return this;
    }

    /** Several adjustments of distinct applications on one line, which is what the per-line clamp is about. */
    RefundFacts applicationsOnOneLine(int linePosition, PromotionType type, long... discounts) {
        for (int index = 0; index < discounts.length; index++) {
            application(index + 1, type, Map.of(linePosition, discounts[index]));
        }
        return this;
    }

    OrderFacts build() {
        // A line's merchant discount is what the adjustments on it took off, which is the stored invariant.
        Map<Integer, Long> byLine = new LinkedHashMap<>();
        for (SelectionInput.SelectionAdjustment adjustment : adjustments) {
            byLine.merge(adjustment.linePosition(), adjustment.discountCentavos(), Math::addExact);
        }
        List<SelectionInput.SelectionLine> priced = new ArrayList<>(lines.size());
        for (SelectionInput.SelectionLine line : lines) {
            priced.add(new SelectionInput.SelectionLine(line.position(), line.lineTotalCentavos(),
                    byLine.getOrDefault(line.position(), 0L), line.taxTreatment(),
                    line.statutoryDiscountEligible(), line.promotionRewardLine(), line.bundleLine()));
        }
        return new OrderFacts(new SelectionFacts(priced, List.copyOf(applications), List.copyOf(adjustments)),
                new OrderFacts.PricedLineKeys(orderItemIdByPosition, quantityByPosition));
    }

    /** Every line's full quantity, which is what "nothing refunded yet" looks like to the calculator. */
    Map<UUID, Integer> everythingLeft() {
        Map<UUID, Integer> left = new LinkedHashMap<>();
        quantityByPosition.forEach((position, quantity) -> left.put(lineId(position), quantity));
        return left;
    }
}
