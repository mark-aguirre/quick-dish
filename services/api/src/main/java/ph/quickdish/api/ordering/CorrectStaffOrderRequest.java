package ph.quickdish.api.ordering;

import java.util.List;
import java.util.UUID;
import ph.quickdish.api.ordering.CheckoutRequest.BundleRequest;
import ph.quickdish.api.ordering.CheckoutRequest.ItemRequest;
import ph.quickdish.api.ordering.CheckoutRequest.StatutoryClaimRequest;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The corrected sale, keyed again in full. It is a new order request and not a patch: an order's lines are
 * immutable by database trigger, so a correction cancels the original and creates a successor rather than editing
 * anything. Every amount is still the server's.
 *
 * @param expectedVersion the version the console read. If the order moved under it the answer is
 *        {@code 409 order-changed} and nothing is cancelled
 * @param reasonCode why the sale is being corrected, recorded on the original order's own staff-action trail
 * @param note the staff member's own explanation, required when the reason explains nothing by itself; it never
 *        reaches a diner or a provider
 * @param statutoryClaim the claim for the corrected sale, decided again by the member holding the ID card. The
 *        cancelled order's claim is not carried over, because a cancelled order's claim verified nothing
 */
public record CorrectStaffOrderRequest(
        @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
        long expectedVersion,
        OrderActionReason reasonCode,
        String note,
        OrderChannel channel,
        UUID tableId,
        List<ItemRequest> items,
        List<BundleRequest> bundles,
        String promoCode,
        StatutoryClaimRequest statutoryClaim) {

    public CorrectStaffOrderRequest {
        if (clientRequestId == null) {
            throw OrderRules.invalid("clientRequestId is required.");
        }
        if (expectedVersion < 0) {
            throw OrderRules.invalid("expectedVersion must be 0 or more.");
        }
        if (reasonCode == null) {
            throw OrderRules.invalid("reasonCode is required.");
        }
        note = OrderRules.validatedNote(note);
        if (note == null && reasonCode == OrderActionReason.OTHER) {
            throw OrderRules.invalid("note is required when reasonCode is OTHER.");
        }
    }

    /**
     * The successor as the shipped create path takes it, so the corrected sale is priced by exactly the code that
     * priced the original: the same cart rules, the same promotion evaluation, the same statutory calculation.
     */
    StaffOrderEntryRequest toEntryRequest() {
        return new StaffOrderEntryRequest(clientRequestId, channel, tableId, items, bundles, promoCode,
                statutoryClaim);
    }
}
