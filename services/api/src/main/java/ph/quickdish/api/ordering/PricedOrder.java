package ph.quickdish.api.ordering;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.catalog.TaxTreatment;

/**
 * An order priced by the server from the live catalog: the exact names and centavo amounts that will be stored as
 * the order's snapshot. {@code lineTotalCentavos = quantity x (unitPriceCentavos + sum of modifier deltas)} and the
 * total is the sum of the line totals.
 */
public record PricedOrder(List<PricedLine> lines, long totalCentavos) {

    public PricedOrder {
        lines = List.copyOf(lines);
    }

    /**
     * The same order with extra server-priced lines appended, such as the reward items a merchant promotion adds.
     * The appended lines keep their positions after every line the customer chose, and the total grows by their
     * catalog amounts; what a promotion then takes off them is a separate adjustment.
     */
    public PricedOrder plus(List<PricedLine> extraLines) {
        if (extraLines.isEmpty()) {
            return this;
        }
        List<PricedLine> combined = new ArrayList<>(lines);
        combined.addAll(extraLines);
        long total = totalCentavos;
        for (PricedLine line : extraLines) {
            total = Math.addExact(total, line.lineTotalCentavos());
        }
        return new PricedOrder(combined, total);
    }

    public record PricedLine(UUID productId, UUID categoryId, String productName, long unitPriceCentavos,
            TaxTreatment taxTreatment, boolean statutoryDiscountEligible, int quantity, String note,
            List<PricedModifier> modifiers, long lineTotalCentavos) {

        public PricedLine {
            modifiers = List.copyOf(modifiers);
        }

        /** Compatibility constructor for calculation tests that predate category-aware promotion pricing. */
        public PricedLine(UUID productId, String productName, long unitPriceCentavos, TaxTreatment taxTreatment,
                boolean statutoryDiscountEligible, int quantity, String note, List<PricedModifier> modifiers,
                long lineTotalCentavos) {
            this(productId, productId, productName, unitPriceCentavos, taxTreatment, statutoryDiscountEligible,
                    quantity, note, modifiers, lineTotalCentavos);
        }

        public long baseTotalCentavos() {
            return Math.multiplyExact(unitPriceCentavos, (long) quantity);
        }

        public long modifierTotalCentavos() {
            long unitModifierTotal = 0;
            for (PricedModifier modifier : modifiers) {
                unitModifierTotal = Math.addExact(unitModifierTotal, modifier.priceDeltaCentavos());
            }
            return Math.multiplyExact(unitModifierTotal, (long) quantity);
        }
    }

    public record PricedModifier(UUID groupId, String groupName, UUID optionId, String optionName,
            long priceDeltaCentavos) {
    }
}
