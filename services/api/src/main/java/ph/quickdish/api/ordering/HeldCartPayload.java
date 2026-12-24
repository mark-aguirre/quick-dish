package ph.quickdish.api.ordering;

import java.util.List;
import ph.quickdish.api.ordering.CheckoutRequest.BundleRequest;
import ph.quickdish.api.ordering.CheckoutRequest.ItemRequest;

/**
 * The content of a parked cart, as it is stored and as it comes back: the staff order request's own items and
 * bundles and nothing else. It is deliberately the request shape rather than a shape of its own, so a recalled
 * cart is placed through {@link StaffOrderEntryService#create} with no pricing or validation code in between.
 *
 * <p>No amount is stored. Every price a payload might have carried is read from the live catalog when the cart is
 * placed, which is what makes a parked cart safe to pick up an hour later.
 */
record HeldCartPayload(List<ItemRequest> items, List<BundleRequest> bundles) {

    HeldCartPayload {
        items = items == null ? List.of() : List.copyOf(items);
        bundles = bundles == null ? List.of() : List.copyOf(bundles);
    }

    /** How many lines the cart shows as: its own lines, counting each filled bundle as the one line it reads as. */
    int lineCount() {
        return items.size() + bundles.size();
    }
}
