package ph.quickdish.api.promotion;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.ordering.CheckoutItems;

/**
 * The strict body of an advisory cart quote. A customer names products, quantities, chosen options, at most one
 * promo code and, optionally, the statutory claim type they intend to present; prices, discounts, totals and
 * promotion identity stay server-owned exactly as at checkout.
 */
public final class PromotionQuoteRequests {

    /** The ordering module's own per-order line limit; a quote may not price a longer cart than checkout accepts. */
    public static final int MAX_ITEMS = 50;
    /** The stored length of a normalised promotion code. */
    public static final int MAX_CODE_LENGTH = 64;

    private PromotionQuoteRequests() {
    }

    /**
     * Everything a quote may carry. There is no client request id because a quote creates nothing.
     *
     * @param statutoryClaimIntent the claim type the diner says they hold, so the quote can compare both lawful
     *        options before checkout. Intent only: no name, no ID type, no ID reference. No claim is created and
     *        nothing is stored. Null means the quote prices the merchant option alone, as it does today.
     */
    public record QuoteRequest(
            @Size(max = MAX_ITEMS) List<@Valid QuoteItemRequest> items,
            @Size(max = MAX_CODE_LENGTH) String promoCode,
            @Size(max = BundleSelection.MAX_BUNDLES) List<@Valid QuoteBundleRequest> bundles,
            StatutoryClaimType statutoryClaimIntent) {

        /** Compatibility constructor for a quote without bundles. */
        public QuoteRequest(List<QuoteItemRequest> items, String promoCode) {
            this(items, promoCode, null, null);
        }

        /** Compatibility constructor for a quote that states no claim intent. */
        public QuoteRequest(List<QuoteItemRequest> items, String promoCode, List<QuoteBundleRequest> bundles) {
            this(items, promoCode, bundles, null);
        }

        /**
         * The quoted cart under the ordering module's own line, quantity, note and option rules, so a quote cannot
         * be priced from a body that checkout would refuse. It is null when the cart is bundles only, exactly as
         * at checkout: the bundles' own items are then the lines of the cart.
         */
        public CheckoutItems toItems() {
            if (items == null || items.isEmpty()) {
                if (checkedBundles().isEmpty()) {
                    throw invalid("A quote needs at least one item or one bundle.");
                }
                return null;
            }
            return new CheckoutItems(items.stream().map(item -> {
                if (item == null || item.quantity() == null) {
                    throw invalid("Every item needs a product and a quantity.");
                }
                return new CheckoutItems.Line(item.productId(), item.quantity(), item.note(),
                        item.modifierOptionIds());
            }).toList());
        }

        /**
         * The entered code as the evaluator will see it, or null when none was entered. Normalising it (trim plus
         * locale-independent uppercase) belongs to {@link PromotionContext}; this only refuses text that cannot be
         * a code at all.
         */
        public String checkedPromoCode() {
            if (promoCode == null) {
                return null;
            }
            if (promoCode.length() > MAX_CODE_LENGTH || promoCode.chars().anyMatch(Character::isISOControl)) {
                throw invalid("promoCode must be at most %d characters without control characters."
                        .formatted(MAX_CODE_LENGTH));
            }
            return promoCode;
        }

        /**
         * The bundles of the quote as the evaluator will see them. Whether each one exists, is still the
         * published revision, and is filled correctly is decided against the published campaign, not here.
         */
        public List<BundleSelection> checkedBundles() {
            if (bundles == null) {
                return List.of();
            }
            return bundles.stream().map(QuoteBundleRequest::toSelection).toList();
        }
    }

    /** One catalog line of the quoted cart, shaped exactly like a checkout item. */
    public record QuoteItemRequest(UUID productId, Integer quantity, String note, List<UUID> modifierOptionIds) {
    }

    /** One bundle of the quoted cart, shaped exactly like a checkout bundle. */
    public record QuoteBundleRequest(
            UUID promotionId,
            Integer revision,
            List<@Valid QuoteBundleGroupRequest> groups) {

        BundleSelection toSelection() {
            if (promotionId == null || revision == null || groups == null) {
                throw invalid("Every bundle needs a promotion, its revision, and its choices.");
            }
            try {
                return selection();
            } catch (IllegalArgumentException exception) {
                throw invalid("Fill every choice of the bundle before adding it.");
            }
        }

        private BundleSelection selection() {
            return new BundleSelection(promotionId, revision, groups.stream().map(group -> {
                if (group == null || group.groupPosition() == null || group.items() == null) {
                    throw invalid("Every bundle choice needs its group and items.");
                }
                return new BundleSelection.GroupSelection(group.groupPosition(), group.items().stream().map(item -> {
                    if (item == null || item.quantity() == null) {
                        throw invalid("Every bundle item needs a product and a quantity.");
                    }
                    return new BundleSelection.ItemSelection(item.productId(), item.quantity(), item.note(),
                            item.modifierOptionIds());
                }).toList());
            }).toList());
        }
    }

    /** What the diner chose inside one group of a quoted bundle. */
    public record QuoteBundleGroupRequest(Integer groupPosition, List<@Valid QuoteItemRequest> items) {
    }

    private static ApiProblemException invalid(String detail) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, detail);
    }
}
