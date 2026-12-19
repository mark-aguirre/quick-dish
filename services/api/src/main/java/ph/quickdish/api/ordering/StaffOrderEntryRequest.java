package ph.quickdish.api.ordering;

import java.util.List;
import java.util.UUID;
import ph.quickdish.api.ordering.CheckoutRequest.BundleRequest;
import ph.quickdish.api.ordering.CheckoutRequest.ItemRequest;
import ph.quickdish.api.ordering.CheckoutRequest.StatutoryClaimRequest;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * What a staff member asks to sell at the counter. Like the diner's {@link CheckoutRequest} it carries no price,
 * discount, VAT figure or total: every amount is the server's, read from the catalog and the published campaigns.
 * There is no customer name, phone or email either; the order number is the call-out reference for a takeout sale.
 *
 * <p>The lines, bundles, promo code and claim are validated by exactly the diner's rules, because they are the
 * diner's own request object: {@link #toCheckoutRequest()} hands them to {@link CheckoutRequest#toCommand}, and
 * the service then puts the channel and the author on the command it returns.
 *
 * @param channel {@code DINE_IN_STAFF} or {@code TAKEOUT}; {@code DINE_IN_QR} belongs to a diner with a scene
 *        token and is refused here
 * @param tableId the table a dine-in order is for, required for {@code DINE_IN_STAFF} and absent for
 *        {@code TAKEOUT}, which is sold at the counter
 */
public record StaffOrderEntryRequest(
        @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
        OrderChannel channel,
        UUID tableId,
        List<ItemRequest> items,
        List<BundleRequest> bundles,
        String promoCode,
        StatutoryClaimRequest statutoryClaim) {

    /**
     * The channel this request may name, refusing the diner's own and a missing one with the same message: a staff
     * request cannot create a diner's order, and nothing about the restaurant is disclosed either way.
     */
    OrderChannel requireStaffChannel() {
        if (channel == null || !channel.isStaffEntered()) {
            throw OrderRules.invalid("channel is required and must be DINE_IN_STAFF or TAKEOUT.");
        }
        if (channel.namesATable() && tableId == null) {
            throw OrderRules.invalid("tableId is required for a DINE_IN_STAFF order.");
        }
        if (!channel.namesATable() && tableId != null) {
            throw OrderRules.invalid("tableId must be absent for a TAKEOUT order, which is sold at the counter.");
        }
        return channel;
    }

    /** The same body a diner sends, so the cart, bundle, code and claim rules are read in exactly one place. */
    CheckoutRequest toCheckoutRequest() {
        return new CheckoutRequest(clientRequestId, items, statutoryClaim, promoCode, bundles);
    }
}
