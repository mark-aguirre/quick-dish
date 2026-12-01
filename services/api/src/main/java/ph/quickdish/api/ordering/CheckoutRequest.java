package ph.quickdish.api.ordering;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.StatutoryClaimType;
import tools.jackson.databind.annotation.JsonDeserialize;

/** The strict browser checkout body; all prices and calculated amounts remain server-owned. */
public record CheckoutRequest(
        @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
        List<ItemRequest> items,
        StatutoryClaimRequest statutoryClaim,
        String promoCode) {

    public static final int CUSTOMER_NAME_MAX = 120;
    public static final int ID_TYPE_MAX = 40;
    public static final int ID_REFERENCE_MAX = 100;
    public static final int PROMO_CODE_MAX = 64;

    /** Compatibility constructor for regular orders and existing tests. */
    public CheckoutRequest(UUID clientRequestId, List<ItemRequest> items) {
        this(clientRequestId, items, null, null);
    }

    /** Compatibility constructor for a claim without an entered promo code. */
    public CheckoutRequest(UUID clientRequestId, List<ItemRequest> items, StatutoryClaimRequest statutoryClaim) {
        this(clientRequestId, items, statutoryClaim, null);
    }

    /** One catalog line. */
    public record ItemRequest(UUID productId, Integer quantity, String note, List<UUID> modifierOptionIds) {
    }

    /** One mutually exclusive Senior Citizen or PWD claim. */
    public record StatutoryClaimRequest(
            StatutoryClaimType type,
            String customerName,
            String idType,
            String idReference) {

        public StatutoryClaimRequest {
            if (type == null) {
                throw OrderRules.invalid("statutoryClaim.type is required.");
            }
            customerName = evidence(customerName, "customerName", CUSTOMER_NAME_MAX);
            idType = evidence(idType, "idType", ID_TYPE_MAX);
            idReference = evidence(idReference, "idReference", ID_REFERENCE_MAX);
        }
    }

    /** Converts customer identifiers into a validated, server-pricing command. */
    public StartCheckoutCommand toCommand(TableResolution table) {
        Objects.requireNonNull(table, "table");
        if (items == null) {
            throw OrderRules.invalid("An order needs between 1 and %d items.".formatted(OrderRules.MAX_LINES));
        }
        List<CheckoutItems.Line> lines = items.stream().map(item -> {
            if (item == null || item.quantity() == null) {
                throw OrderRules.invalid("Every item needs a product and a quantity.");
            }
            return new CheckoutItems.Line(item.productId(), item.quantity(), item.note(), item.modifierOptionIds());
        }).toList();
        StartCheckoutCommand.StatutoryClaim claim = statutoryClaim == null ? null
                : new StartCheckoutCommand.StatutoryClaim(statutoryClaim.type(), statutoryClaim.customerName(),
                        statutoryClaim.idType(), statutoryClaim.idReference());
        return new StartCheckoutCommand(table, clientRequestId, new CheckoutItems(lines), claim,
                normalizedPromoCode());
    }

    /**
     * The one entered code, trimmed and upper-cased independently of any locale. An absent or blank value is no
     * code at all; whether the code exists, belongs to this restaurant or can be used is never answered here.
     */
    private String normalizedPromoCode() {
        if (promoCode == null) {
            return null;
        }
        String normalized = promoCode.trim().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return null;
        }
        int length = normalized.codePointCount(0, normalized.length());
        if (length > PROMO_CODE_MAX || normalized.codePoints().anyMatch(Character::isISOControl)) {
            throw OrderRules.invalid("promoCode must contain at most %d safe characters."
                    .formatted(PROMO_CODE_MAX));
        }
        return normalized;
    }

    private static String evidence(String value, String field, int max) {
        if (value == null) {
            throw OrderRules.invalid("statutoryClaim.%s is required.".formatted(field));
        }
        String normalized = value.trim();
        int length = normalized.codePointCount(0, normalized.length());
        if (length < 1 || length > max || normalized.codePoints().anyMatch(Character::isISOControl)) {
            throw OrderRules.invalid("statutoryClaim.%s must contain 1 to %d safe characters."
                    .formatted(field, max));
        }
        return normalized;
    }
}
