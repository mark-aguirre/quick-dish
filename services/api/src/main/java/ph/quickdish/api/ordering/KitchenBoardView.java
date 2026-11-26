package ph.quickdish.api.ordering;

import java.util.List;

/**
 * The kitchen board: every paid order of the signed-in restaurant that is not yet completed ({@code NEW},
 * {@code ACCEPTED}, {@code PREPARING}, {@code READY}), the longest-waiting first. Orders that are awaiting payment or
 * whose payment failed are never part of it.
 *
 * @param orders the orders, ordered by when each reached the kitchen, then by order number
 * @param truncated whether more paid unfinished orders existed than the 300 returned
 */
public record KitchenBoardView(List<KitchenOrderView> orders, boolean truncated) {
}
