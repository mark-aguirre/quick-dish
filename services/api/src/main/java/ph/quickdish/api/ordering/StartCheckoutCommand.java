package ph.quickdish.api.ordering;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.DiscountPreference;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.promotion.BundleSelection;

/**
 * A request to create a server-priced order, optionally with one statutory claim, one entered promo code, and the
 * bundles the diner filled.
 *
 * @param items the lines the diner chose themselves, or null when their whole order is bundles; the order's own
 *        lines are then the items of those bundles, so an order is still never empty
 * @param promoCode the single code the diner entered, already trimmed and upper-cased, or null
 * @param bundles the bundles the diner chose; their items are not also part of {@code items}
 * @param channel where the order comes from; a diner's own request is always {@link OrderChannel#DINE_IN_QR}
 * @param createdByStaffId the staff member who entered the order, set for a staff channel and null for a diner's
 */
public record StartCheckoutCommand(TableResolution table, UUID clientRequestId, CheckoutItems items,
        StatutoryClaim statutoryClaim, String promoCode, List<BundleSelection> bundles, OrderChannel channel,
        UUID createdByStaffId) {

    public StartCheckoutCommand {
        Objects.requireNonNull(table, "table");
        channel = channel == null ? OrderChannel.DINE_IN_QR : channel;
        bundles = List.copyOf(bundles == null ? List.of() : bundles);
        if (items == null && bundles.isEmpty()) {
            throw OrderRules.invalid("An order needs between 1 and %d items.".formatted(OrderRules.MAX_LINES));
        }
        if (channel.isStaffEntered() == (createdByStaffId == null)) {
            throw new IllegalArgumentException("A staff-entered order names its author, and only one does");
        }
    }

    /** Existing regular-checkout call sites have no statutory claim and no code. */
    public StartCheckoutCommand(TableResolution table, UUID clientRequestId, CheckoutItems items) {
        this(table, clientRequestId, Objects.requireNonNull(items, "items"), null, null, List.of());
    }

    /** Existing claim call sites have no code. */
    public StartCheckoutCommand(TableResolution table, UUID clientRequestId, CheckoutItems items,
            StatutoryClaim statutoryClaim) {
        this(table, clientRequestId, items, statutoryClaim, null, List.of());
    }

    /** Call sites that predate bundles. */
    public StartCheckoutCommand(TableResolution table, UUID clientRequestId, CheckoutItems items,
            StatutoryClaim statutoryClaim, String promoCode) {
        this(table, clientRequestId, items, statutoryClaim, promoCode, List.of());
    }

    /** Every diner call site, which names no channel because a scene token can only be one. */
    public StartCheckoutCommand(TableResolution table, UUID clientRequestId, CheckoutItems items,
            StatutoryClaim statutoryClaim, String promoCode, List<BundleSelection> bundles) {
        this(table, clientRequestId, items, statutoryClaim, promoCode, bundles, OrderChannel.DINE_IN_QR, null);
    }

    /**
     * @param preference what the claimant asked the selection to do; an absent value is {@code BEST}, the better
     *        of the two options
     */
    public record StatutoryClaim(StatutoryClaimType type, DiscountPreference preference, String customerName,
            String idType, String idReference, ClaimConsent consent) {

        public StatutoryClaim {
            Objects.requireNonNull(type, "type");
            preference = preference == null ? DiscountPreference.BEST : preference;
            Objects.requireNonNull(customerName, "customerName");
            Objects.requireNonNull(idType, "idType");
            Objects.requireNonNull(idReference, "idReference");
        }

        /** Call sites that predate the preference, for which it is {@code BEST}. */
        public StatutoryClaim(StatutoryClaimType type, String customerName, String idType, String idReference) {
            this(type, DiscountPreference.BEST, customerName, idType, idReference, null);
        }

        /** Call sites that predate the privacy notice, which carry no acknowledgement. */
        public StatutoryClaim(StatutoryClaimType type, DiscountPreference preference, String customerName,
                String idType, String idReference) {
            this(type, preference, customerName, idType, idReference, null);
        }
    }

    /**
     * The claimant's acknowledgement as the request carried it. The channel is not here: {@code CheckoutService}
     * derives it from the order's own channel, so a browser cannot claim to be a counter.
     */
    public record ClaimConsent(String noticeVersion, boolean acknowledged) {
    }
}
