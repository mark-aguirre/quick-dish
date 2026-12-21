package ph.quickdish.api.kitchen;

import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import ph.quickdish.api.ordering.KitchenBoardView;
import ph.quickdish.api.ordering.KitchenOrderService;
import ph.quickdish.api.ordering.KitchenOrderView;
import ph.quickdish.api.ordering.OrderStatus;

/**
 * The kitchen's use cases: read the board and move one of an order's tickets through
 * {@code NEW -> PREPARING -> COMPLETED}; historical {@code ACCEPTED} and {@code READY} orders can complete directly.
 * They are open to {@code ADMIN} and {@code KITCHEN}
 * staff (a user may hold either role; neither implies the other) and act only on the restaurant bound from the
 * verified access token. The orders themselves, the one-step rule and the version check belong to
 * {@link KitchenOrderService}, which owns them and repeats the role check; this class is the kitchen's entry point to
 * them. The live stream hears about a transition only after its transaction commits (see
 * {@link TenantOrderEventBroker}).
 */
@Service
@PreAuthorize("hasAuthority('PERM_KITCHEN_BOARD')")
public class OrderTransitionService {

    private final KitchenOrderService orders;

    OrderTransitionService(KitchenOrderService orders) {
        this.orders = orders;
    }

    /** The signed-in restaurant's paid, unfinished orders, longest-waiting first. */
    public KitchenBoardView board() {
        return orders.board();
    }

    /**
     * One paid order for a printed ticket, including a {@code COMPLETED} one, so a ticket can be reprinted after
     * the order has left the board.
     *
     * @param orderId the order to read
     * @return the order as the kitchen works it
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} for an order the restaurant does not
     *         have, one that is not paid, and one that was cancelled
     */
    public KitchenOrderView order(UUID orderId) {
        return orders.order(orderId);
    }

    /**
     * @param orderId the order to move
     * @param expectedVersion the {@code version} the caller last saw
     * @param stationId which of the order's tickets to move, or null to let its own tickets decide
     * @param target the selected ticket's next status
     * @return the order after the change, with its new version
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} for an order the restaurant does not
     *         have or a station it has no ticket at, {@code 409} for a stale version, a lost race, an unpaid
     *         order, an order whose work is split with no ticket named, or a status that is not the next step
     */
    public KitchenOrderView transition(UUID orderId, long expectedVersion, UUID stationId, OrderStatus target) {
        return orders.advance(orderId, expectedVersion, stationId, target);
    }
}
