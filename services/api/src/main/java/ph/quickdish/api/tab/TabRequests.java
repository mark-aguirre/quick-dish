package ph.quickdish.api.tab;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.discount.DiscountPreference;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.ordering.CheckoutRequest;
import ph.quickdish.api.ordering.CheckoutRequest.BundleRequest;
import ph.quickdish.api.ordering.CheckoutRequest.ItemRequest;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.promotion.BundleSelection;

/**
 * What a caller may send to the tab routes. Shape and bounds are checked here by bean validation; the rules that
 * span rows — that an assignment covers every live unit exactly once, that a claim names a share the plan has,
 * that the target table of a move has no bill of its own — are checked by the services, which see the whole tab.
 *
 * <p>No body carries a price, an amount or a share total: every figure is decided by the server from the rounds it
 * already stored.
 */
public final class TabRequests {

    /** The contract's own cap on one order, which a round is. The order path applies the same limit. */
    private static final int MAX_LINES = 50;

    /** The contract's own cap on one promotion code. */
    private static final int MAX_PROMO_CODE = 64;

    private TabRequests() {
    }

    /**
     * How to split the bill. {@code shareCount} is required for an even split and forbidden otherwise;
     * {@code assignments} is required for an items or seats split and forbidden otherwise.
     *
     * @param clientRequestId the diner's own key for this one plan, so a double-tapped confirm replays it
     * @param statutoryClaim at most one claim per plan, naming the share that claims it
     */
    public record CreateSplitRequest(
            @NotNull UUID clientRequestId,
            @NotNull TabSplitMode mode,
            @Min(TabRules.MIN_SPLIT_SHARES) @Max(TabRules.MAX_SHARES) Integer shareCount,
            @Size(max = TabRules.MAX_ASSIGNMENTS) List<@Valid AssignmentRequest> assignments,
            @Valid ShareClaimRequest statutoryClaim) {
    }

    /** Whole units of one round's line, assigned to one share. A share of a unit is not an assignment. */
    public record AssignmentRequest(
            @NotNull UUID roundPublicId,
            @NotNull UUID orderItemId,
            @NotNull @Min(1) @Max(99) Integer quantity,
            @NotNull @Min(0) @Max(TabRules.MAX_SHARES - 1) Integer shareIndex) {
    }

    /**
     * A Senior or PWD claim made on one share. The evidence fields are the same ones a claimed order submits and
     * are validated the same way; the name and the identifier are encrypted at rest and never returned to a
     * diner's route.
     */
    public record ShareClaimRequest(
            @NotNull @Min(0) @Max(TabRules.MAX_SHARES - 1) Integer shareIndex,
            @NotNull StatutoryClaimType type,
            DiscountPreference preference,
            @NotBlank @Size(max = 120) String customerName,
            @NotBlank @Size(max = 40) String idType,
            @NotBlank @Size(max = 40) String idReference,
            @Valid ShareClaimConsentRequest consent) {

        /** Compatibility constructor for the call sites that predate the privacy notice. */
        public ShareClaimRequest(Integer shareIndex, StatutoryClaimType type, DiscountPreference preference,
                String customerName, String idType, String idReference) {
            this(shareIndex, type, preference, customerName, idType, idReference, null);
        }
    }

    /**
     * The claimant's acknowledgement of the privacy notice: ticked on their own device when the diners split the
     * bill themselves, and attested by the cashier who showed them the notice when the counter prepares it. Which
     * of the two it was is derived from the authenticated caller and never from this body, so a request can
     * never claim to be a counter.
     *
     * @param noticeVersion the version the claimant was shown, stored as sent
     * @param acknowledged true only; false is the same refusal as an absent consent block
     */
    public record ShareClaimConsentRequest(
            @NotNull @Pattern(regexp = "[A-Z0-9_.]{1,40}") String noticeVersion,
            @NotNull Boolean acknowledged) {
    }

    /**
     * Close this tab and say why. No amount can be named: the unpaid remainder is computed from the shares that
     * were never paid, so a walkout is a figure in the report rather than a note nobody can add up.
     */
    public record CloseTabRequest(
            @NotNull UUID clientRequestId,
            @NotNull TabCloseReason reason,
            @Size(min = 1, max = 500) String note) {
    }

    /** Move this tab, and the kitchen tickets of its live rounds, to another table. */
    public record MoveTabRequest(@NotNull UUID clientRequestId, @NotNull UUID tableId) {
    }

    /**
     * Open this table's tab from the console, or join the one it already has. Joining is the same act as opening,
     * which is what makes the request safe to repeat: a table that already has a live tab answers that tab.
     */
    public record OpenTabRequest(@NotNull UUID clientRequestId, @NotNull UUID tableId) {
    }

    /**
     * One round a member of staff keyed on this tab. It is the diner's checkout body without the claim: a Senior
     * or PWD claim belongs to the share its holder pays, never to a round several diners eat from, which
     * {@code CheckoutService.placeRound} refuses outright.
     *
     * @param items the lines the cashier keyed; it may be empty only when {@code bundles} is not
     */
    public record StaffRoundRequest(
            @NotNull UUID clientRequestId,
            @Size(max = MAX_LINES) List<@Valid ItemRequest> items,
            @Size(max = MAX_PROMO_CODE) String promoCode,
            @Size(max = BundleSelection.MAX_BUNDLES) List<@Valid BundleRequest> bundles) {

        /** The same body a diner sends, so the cart, bundle and code rules are read in exactly one place. */
        public CheckoutRequest toCheckoutRequest() {
            return new CheckoutRequest(clientRequestId, items, null, promoCode, bundles);
        }
    }

    /** Void one unpaid share. A paid share is never voidable; it is refunded instead. */
    public record VoidShareRequest(
            @NotNull UUID clientRequestId,
            @NotNull OrderActionReason reasonCode,
            @Size(min = 1, max = 500) String note,
            @Pattern(regexp = "[A-Za-z0-9_-]{43}") String managerOverrideToken) {
    }
}
