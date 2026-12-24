package ph.quickdish.api.ordering;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.ordering.CheckoutRequest.BundleRequest;
import ph.quickdish.api.ordering.CheckoutRequest.ItemRequest;

/**
 * Response bodies of the held-cart API. A cart carries no amount of any kind: it has no price until it is placed,
 * and a stored total would be a figure nothing guarantees. It carries no claim evidence either — only the id of
 * the claim already captured for the sale.
 */
public final class HeldCartViews {

    private HeldCartViews() {
    }

    /**
     * The staff member who parked the cart, by the name the console shows. No email and no role: the question a
     * held-cart list answers is whose cart this is, not who they are.
     */
    public record HeldBy(UUID id, String displayName) {
    }

    /**
     * One parked cart with everything the point of sale needs to reload it.
     *
     * @param tableLabel the table's label as it stood when the cart was held, for the counter to read
     * @param lineCount how many lines the cart holds, so a list can show it without sending every line
     * @param recalledAt when a terminal picked it up, or null while it is still parked
     * @param replayed true when this request key had already done this act and nothing changed now. It is not part
     *        of the response body — the {@code 200} rather than the {@code 201} is what says it — and exists so the
     *        controller can choose between the two
     */
    public record HeldCartView(
            UUID id,
            String label,
            HeldCartState state,
            OrderChannel channel,
            UUID tableId,
            String tableLabel,
            int lineCount,
            List<ItemRequest> items,
            List<BundleRequest> bundles,
            String promoCode,
            UUID statutoryClaimId,
            HeldBy heldBy,
            Instant heldAt,
            Instant recalledAt,
            @JsonIgnore boolean replayed) {
    }

    /** One row of the held-cart list. It carries no lines, so the list stays small. */
    public record HeldCartSummary(UUID id, String label, HeldCartState state, OrderChannel channel,
            String tableLabel, int lineCount, HeldBy heldBy, Instant heldAt) {
    }

    /** One page of held carts, newest first. */
    public record HeldCartPage(List<HeldCartSummary> items, int page, int size, long totalElements,
            int totalPages) {
    }
}
