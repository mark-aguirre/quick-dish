package ph.quickdish.api.ordering;

import java.util.List;
import java.util.UUID;
import ph.quickdish.api.ordering.CheckoutRequest.BundleRequest;
import ph.quickdish.api.ordering.CheckoutRequest.ItemRequest;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * What a cashier asks to park. It is {@link StaffOrderEntryRequest} without the commitment: the same channel,
 * table, lines, bundles and promotion code, and no price, discount, VAT figure or total, because nothing here is
 * priced until the cart is recalled and placed.
 *
 * <p>The claim is carried by reference. A cart names the claim already captured for this sale by id, never the
 * holder's name or ID reference, so no part of a person's identification is copied into a row every terminal of
 * the restaurant can read.
 *
 * @param label what the cashier wants to find the cart by, such as a customer's first name; optional
 * @param statutoryClaimId a claim already captured for this sale, by reference only
 */
public record HoldCartRequest(
        @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
        String label,
        OrderChannel channel,
        UUID tableId,
        List<ItemRequest> items,
        List<BundleRequest> bundles,
        String promoCode,
        UUID statutoryClaimId) {

    static final int LABEL_MAX = 60;

    public HoldCartRequest {
        if (clientRequestId == null) {
            throw OrderRules.invalid("clientRequestId is required.");
        }
        label = validatedLabel(label);
    }

    /**
     * The channel this cart may name, under exactly the staff order path's rules: a diner's own channel cannot be
     * parked, a dine-in cart names a table and a takeout cart is sold at the counter.
     */
    OrderChannel requireStaffChannel() {
        if (channel == null || !channel.isStaffEntered()) {
            throw OrderRules.invalid("channel is required and must be DINE_IN_STAFF or TAKEOUT.");
        }
        if (channel.namesATable() && tableId == null) {
            throw OrderRules.invalid("tableId is required for a DINE_IN_STAFF cart.");
        }
        if (!channel.namesATable() && tableId != null) {
            throw OrderRules.invalid("tableId must be absent for a TAKEOUT cart, which is sold at the counter.");
        }
        return channel;
    }

    /** The lines and bundles of the cart, refusing a cart that holds nothing and one above the order's own cap. */
    HeldCartPayload payload() {
        List<ItemRequest> lines = items == null ? List.of() : items;
        List<BundleRequest> selected = bundles == null ? List.of() : bundles;
        if (lines.isEmpty() && selected.isEmpty()) {
            throw OrderRules.invalid("A cart needs at least one item or bundle to be held.");
        }
        if (lines.size() > OrderRules.MAX_LINES) {
            throw OrderRules.invalid("A cart may hold at most %d items.".formatted(OrderRules.MAX_LINES));
        }
        for (ItemRequest line : lines) {
            if (line == null || line.productId() == null || line.quantity() == null) {
                throw OrderRules.invalid("Every item needs a product and a quantity.");
            }
        }
        return new HeldCartPayload(lines, selected);
    }

    private static String validatedLabel(String label) {
        if (label == null) {
            return null;
        }
        String trimmed = label.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.codePointCount(0, trimmed.length()) > LABEL_MAX
                || trimmed.codePoints().anyMatch(Character::isISOControl)) {
            throw OrderRules.invalid("label must contain at most %d safe characters.".formatted(LABEL_MAX));
        }
        return trimmed;
    }
}
