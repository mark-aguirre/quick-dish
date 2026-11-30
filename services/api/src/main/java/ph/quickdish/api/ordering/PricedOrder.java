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

    public record PricedLine(UUID productId, String productName, long unitPriceCentavos,
            TaxTreatment taxTreatment, boolean statutoryDiscountEligible, int quantity, String note,
            List<PricedModifier> modifiers, long lineTotalCentavos) {

        public PricedLine {
            modifiers = List.copyOf(modifiers);
        }
    }

    public record PricedModifier(UUID groupId, String groupName, UUID optionId, String optionName,
            long priceDeltaCentavos) {
    }
}
