package ph.quickdish.api.ordering;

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
