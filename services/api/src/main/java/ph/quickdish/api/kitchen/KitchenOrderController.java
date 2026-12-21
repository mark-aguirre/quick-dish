package ph.quickdish.api.kitchen;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.ordering.KitchenBoardView;
import ph.quickdish.api.ordering.KitchenOrderView;
import ph.quickdish.api.ordering.OrderStatus;

/**
 * The kitchen board, one order for a printed ticket, and the workflow endpoint, for {@code ADMIN} and
 * {@code KITCHEN} staff. Transport only: the
 * restaurant is never read from the request; it comes from the access token through the service. Responses are never
 * cached, because the board changes whenever any screen acts.
 */
@RestController
@RequestMapping("/api/staff/v1/kitchen/orders")
@PreAuthorize("hasAuthority('PERM_KITCHEN_BOARD')")
class KitchenOrderController {

    private final OrderTransitionService transitions;

    KitchenOrderController(OrderTransitionService transitions) {
        this.transitions = transitions;
    }

    @GetMapping
    ResponseEntity<KitchenBoardView> board() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(transitions.board());
    }

    @GetMapping("/{orderId}")
    ResponseEntity<KitchenOrderView> order(@PathVariable UUID orderId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(transitions.order(orderId));
    }

    @PostMapping("/{orderId}/transitions")
    ResponseEntity<KitchenOrderView> transition(@PathVariable UUID orderId,
            @Valid @RequestBody TransitionRequest request) {
        KitchenOrderView moved = transitions.transition(orderId, request.expectedVersion(), request.stationId(),
                request.targetStatus());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(moved);
    }

    /**
     * The body of a transition: the version the caller last saw, which of the order's tickets it moves, and the
     * status it wants that ticket to reach. Unknown properties are rejected by the Jackson configuration, and no
     * restaurant can be named.
     *
     * @param expectedVersion the order's {@code version} from the board or the last transition
     * @param stationId the {@code stationId} of the ticket to move, or null for the order's kitchen-board ticket.
     *        Absent on an order with exactly one ticket is that ticket, which is every client written before
     *        tickets existed
     * @param targetStatus the selected ticket's next status
     */
    record TransitionRequest(
            @NotNull @Min(0) Long expectedVersion,
            UUID stationId,
            @NotNull OrderStatus targetStatus) {
    }
}
