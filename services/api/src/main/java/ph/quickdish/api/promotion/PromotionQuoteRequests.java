package ph.quickdish.api.promotion;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.ordering.CheckoutItems;

/**
 * The strict body of an advisory cart quote. A customer names products, quantities, chosen options and at most one
 * promo code; prices, discounts, totals and promotion identity stay server-owned exactly as at checkout.
 */
public final class PromotionQuoteRequests {

    /** The ordering module's own per-order line limit; a quote may not price a longer cart than checkout accepts. */
    public static final int MAX_ITEMS = 50;
    /** The stored length of a normalised promotion code. */
    public static final int MAX_CODE_LENGTH = 64;

    private PromotionQuoteRequests() {
    }

    /** Everything a quote may carry. There is no client request id because a quote creates nothing. */
    public record QuoteRequest(
            @NotNull @Size(min = 1, max = MAX_ITEMS) List<@Valid QuoteItemRequest> items,
            @Size(max = MAX_CODE_LENGTH) String promoCode) {

        /**
         * The quoted cart under the ordering module's own line, quantity, note and option rules, so a quote cannot
         * be priced from a body that checkout would refuse.
         */
        public CheckoutItems toItems() {
            if (items == null) {
                throw invalid("A quote needs between 1 and %d items.".formatted(MAX_ITEMS));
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
    }

    /** One catalog line of the quoted cart, shaped exactly like a checkout item. */
    public record QuoteItemRequest(UUID productId, Integer quantity, String note, List<UUID> modifierOptionIds) {
    }

    private static ApiProblemException invalid(String detail) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, detail);
    }
}
