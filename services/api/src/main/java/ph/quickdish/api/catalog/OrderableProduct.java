package ph.quickdish.api.catalog;

import java.util.List;
import java.util.UUID;

/**
 * What the ordering feature may know about one product at the moment of checkout: the live, orderable state of the
 * product and its choices, in display order. It is a read-only copy, so ordering never holds a catalog entity. Prices
 * are whole PHP centavos. Only options a customer can pick right now are listed; a group whose options are all
 * switched off is still listed (with no options) so a required group is seen as unsatisfiable.
 */
public record OrderableProduct(UUID id, UUID categoryId, String name, long priceCentavos,
        TaxTreatment taxTreatment, boolean statutoryDiscountEligible, List<OrderableGroup> groups) {

    public OrderableProduct {
        groups = List.copyOf(groups);
    }

    /** Compatibility constructor for callers that do not consume category-aware promotion pricing. */
    public OrderableProduct(UUID id, String name, long priceCentavos, TaxTreatment taxTreatment,
            boolean statutoryDiscountEligible, List<OrderableGroup> groups) {
        this(id, id, name, priceCentavos, taxTreatment, statutoryDiscountEligible, groups);
    }

    /** Compatibility constructor for tests and callers that use the launch defaults. */
    public OrderableProduct(UUID id, String name, long priceCentavos, List<OrderableGroup> groups) {
        this(id, id, name, priceCentavos, TaxTreatment.VATABLE, true, groups);
    }

    public record OrderableGroup(UUID id, String name, int minSelections, int maxSelections,
            List<OrderableOption> options) {

        public OrderableGroup {
            options = List.copyOf(options);
        }
    }

    public record OrderableOption(UUID id, String name, long priceDeltaCentavos) {
    }
}
