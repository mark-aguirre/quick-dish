package ph.quickdish.api.tenant;

import java.time.Instant;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The pause switch as other features see it. It is the only type they import for this: nothing outside the tenant
 * feature reads the restaurant row itself.
 *
 * <p>The refusal is {@code 423 Locked} with the problem type {@code urn:quickdish:problem:ordering-paused}, which
 * is the machine-readable code a client branches on; the {@code detail} carries the restaurant's own message when
 * it set one. A pause is enforced on exactly three public routes - checkout, the cart quote and starting payment
 * for an order that has no hosted checkout session yet - and nowhere else. The menu stays readable, and the
 * webhook, settlement and expiry paths never consult the switch, so money that was authorized is always recorded
 * and its order always reaches the kitchen.
 */
@Service
public class OrderingAvailability {

    /** The stable problem code of a paused refusal. */
    public static final String PROBLEM_CODE = "ordering-paused";

    /** What a diner is told when the restaurant set no message of its own. */
    public static final String DEFAULT_MESSAGE =
            "The restaurant has paused new orders. Please ask a staff member for help.";

    private static final Logger LOG = LoggerFactory.getLogger(OrderingAvailability.class);

    private final RestaurantRepository restaurants;

    OrderingAvailability(RestaurantRepository restaurants) {
        this.restaurants = restaurants;
    }

    /**
     * The restaurant's switch. A tenant with no row reads as accepting orders: whether the restaurant exists is
     * decided by the route's own lookup (a non-disclosing 404), not by this guard.
     */
    @Transactional(readOnly = true)
    public OrderingState state(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        return restaurants.findById(tenant.value())
                .map(Restaurant::orderingState)
                .orElseGet(() -> OrderingState.accepting(Instant.EPOCH));
    }

    /**
     * Fails fast before a public route does any work. Checkout repeats the check inside its own transaction, under
     * the lock it already holds on the restaurant row, which is the authoritative one.
     *
     * @throws ApiProblemException 423 when the restaurant has paused new orders
     */
    public void requireAccepting(TenantId tenant) {
        OrderingState state = state(tenant);
        if (!state.acceptingOrders()) {
            LOG.debug("Request refused: ordering is paused");
            throw paused(state.note());
        }
    }

    /** The one paused refusal, so every enforcement point answers identically. */
    public static ApiProblemException paused(String note) {
        String detail = note == null || note.isBlank() ? DEFAULT_MESSAGE : note;
        return new ApiProblemException(HttpStatus.LOCKED, detail, PROBLEM_CODE);
    }
}
