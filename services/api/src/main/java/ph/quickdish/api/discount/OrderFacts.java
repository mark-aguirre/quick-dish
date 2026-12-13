package ph.quickdish.api.discount;

import java.util.Map;
import java.util.UUID;

/**
 * The facts one order was priced from, plus the stored line each position came from and how many units it sold.
 *
 * <p>The two per-position values live here rather than on {@link SelectionInput.SelectionLine} because a
 * pre-checkout quote has neither: it has no order, so no {@code order_items} row and no line id. Keeping them out
 * of the audited selection shape is what lets the refund path address lines by {@code order_items.id} without
 * changing what a stored selection records.
 */
record OrderFacts(SelectionFacts facts, PricedLineKeys keys) {

    /** The stored line and the sold quantity of each line position of one order. */
    record PricedLineKeys(Map<Integer, UUID> orderItemIdByPosition, Map<Integer, Integer> quantityByPosition) {

        PricedLineKeys {
            orderItemIdByPosition = Map.copyOf(orderItemIdByPosition);
            quantityByPosition = Map.copyOf(quantityByPosition);
        }
    }
}
