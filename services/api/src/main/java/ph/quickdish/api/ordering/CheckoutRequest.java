package ph.quickdish.api.ordering;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.DiscountPreference;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.promotion.BundleSelection;
import tools.jackson.databind.annotation.JsonDeserialize;

/** The strict browser checkout body; all prices and calculated amounts remain server-owned. */
public record CheckoutRequest(
        @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
        List<ItemRequest> items,
        StatutoryClaimRequest statutoryClaim,
        String promoCode,
        List<BundleRequest> bundles) {

    public static final int CUSTOMER_NAME_MAX = 120;
    public static final int ID_TYPE_MAX = 40;
    public static final int ID_REFERENCE_MAX = 100;
    public static final int PROMO_CODE_MAX = 64;

    /** Compatibility constructor for regular orders and existing tests. */
    public CheckoutRequest(UUID clientRequestId, List<ItemRequest> items) {
        this(clientRequestId, items, null, null, null);
    }

    /** Compatibility constructor for a claim without an entered promo code. */
    public CheckoutRequest(UUID clientRequestId, List<ItemRequest> items, StatutoryClaimRequest statutoryClaim) {
        this(clientRequestId, items, statutoryClaim, null, null);
    }

    /** Compatibility constructor for an order without bundles. */
    public CheckoutRequest(UUID clientRequestId, List<ItemRequest> items, StatutoryClaimRequest statutoryClaim,
            String promoCode) {
        this(clientRequestId, items, statutoryClaim, promoCode, null);
    }

    /** One catalog line. */
    public record ItemRequest(UUID productId, Integer quantity, String note, List<UUID> modifierOptionIds) {
    }

    /**
     * One bundle the diner filled: the campaign and published revision they were shown, and what they chose in
     * each of its groups. It carries no price; the server reads the published bundle price.
     */
    public record BundleRequest(UUID promotionId, Integer revision, List<BundleGroupRequest> groups) {
    }

    /** What the diner chose inside one group of a bundle. */
    public record BundleGroupRequest(Integer groupPosition, List<ItemRequest> items) {
    }

    /**
     * One mutually exclusive Senior Citizen or PWD claim.
     *
     * @param preference what the claimant asks the selection to do; absent or null is {@code BEST}. It sits
     *        inside the claim, so a preference without a claim is structurally impossible.
     */
    public record StatutoryClaimRequest(
            StatutoryClaimType type,
            DiscountPreference preference,
            String customerName,
            String idType,
            String idReference,
            ConsentRequest consent) {

        public StatutoryClaimRequest {
            if (type == null) {
                throw OrderRules.invalid("statutoryClaim.type is required.");
            }
            preference = preference == null ? DiscountPreference.BEST : preference;
            customerName = evidence(customerName, "customerName", CUSTOMER_NAME_MAX);
            idType = evidence(idType, "idType", ID_TYPE_MAX);
            idReference = evidence(idReference, "idReference", ID_REFERENCE_MAX);
        }

        /** Compatibility constructor for a claimant who states no preference, which is {@code BEST}. */
        public StatutoryClaimRequest(StatutoryClaimType type, String customerName, String idType,
                String idReference) {
            this(type, DiscountPreference.BEST, customerName, idType, idReference, null);
        }

        /** Compatibility constructor for the call sites that predate the privacy notice. */
        public StatutoryClaimRequest(StatutoryClaimType type, DiscountPreference preference, String customerName,
                String idType, String idReference) {
            this(type, preference, customerName, idType, idReference, null);
        }
    }

    /**
     * The claimant's acknowledgement of the privacy notice, collected with the evidence it is about.
     *
     * <p>Neither the channel nor the recording staff member can be named here: a counter attestation is told apart
     * from a diner's own tick by the order's channel, which the server knows and the body cannot claim.
     *
     * @param noticeVersion the version the claimant was actually shown, taken from the menu payload. It is stored
     *        as sent, because it is a record of what was displayed and not an assertion the server re-checks: a
     *        stale cached page is not something a diner can fix, and it must never cost them a lawful discount
     * @param acknowledged true only; false is the same refusal as an absent consent block
     */
    public record ConsentRequest(String noticeVersion, Boolean acknowledged) {

        private static final int VERSION_MAX = 40;
        private static final java.util.regex.Pattern VERSION =
                java.util.regex.Pattern.compile("[A-Z0-9_.]{1,40}");

        public ConsentRequest {
            if (noticeVersion == null || !VERSION.matcher(noticeVersion).matches()) {
                throw OrderRules.invalid(
                        "statutoryClaim.consent.noticeVersion must be 1 to %d characters of A-Z, 0-9, '_' and '.'."
                                .formatted(VERSION_MAX));
            }
            acknowledged = acknowledged != null && acknowledged;
        }
    }

    /** Converts customer identifiers into a validated, server-pricing command. */
    public StartCheckoutCommand toCommand(TableResolution table) {
        Objects.requireNonNull(table, "table");
        List<BundleSelection> selected = selectedBundles();
        if (items == null || (items.isEmpty() && !selected.isEmpty())) {
            if (selected.isEmpty()) {
                throw OrderRules.invalid("An order needs between 1 and %d items."
                        .formatted(OrderRules.MAX_LINES));
            }
            // An order of bundles only carries no lines of its own; the bundles' items are the order's lines.
            return new StartCheckoutCommand(table, clientRequestId, null, claim(), normalizedPromoCode(), selected);
        }
        List<CheckoutItems.Line> lines = items.stream().map(item -> {
            if (item == null || item.quantity() == null) {
                throw OrderRules.invalid("Every item needs a product and a quantity.");
            }
            return new CheckoutItems.Line(item.productId(), item.quantity(), item.note(), item.modifierOptionIds());
        }).toList();
        return new StartCheckoutCommand(table, clientRequestId, new CheckoutItems(lines), claim(),
                normalizedPromoCode(), selected);
    }

    private StartCheckoutCommand.StatutoryClaim claim() {
        if (statutoryClaim == null) {
            return null;
        }
        ConsentRequest consent = statutoryClaim.consent();
        return new StartCheckoutCommand.StatutoryClaim(statutoryClaim.type(), statutoryClaim.preference(),
                statutoryClaim.customerName(), statutoryClaim.idType(), statutoryClaim.idReference(),
                consent == null ? null
                        : new StartCheckoutCommand.ClaimConsent(consent.noticeVersion(), consent.acknowledged()));
    }

    /**
     * The bundles of the request in the shape the promotion module validates. Only the obvious shape is checked
     * here; which campaign and revision a bundle names, and whether its groups are filled correctly, is decided
     * against the published campaign.
     */
    private List<BundleSelection> selectedBundles() {
        if (bundles == null) {
            return List.of();
        }
        if (bundles.size() > BundleSelection.MAX_BUNDLES) {
            throw OrderRules.invalid("An order may carry at most %d bundles."
                    .formatted(BundleSelection.MAX_BUNDLES));
        }
        try {
            return bundles.stream().map(CheckoutRequest::toSelection).toList();
        } catch (IllegalArgumentException exception) {
            throw OrderRules.invalid("Fill every choice of the bundle before ordering it.");
        }
    }

    private static BundleSelection toSelection(BundleRequest bundle) {
        if (bundle == null || bundle.promotionId() == null || bundle.revision() == null
                || bundle.groups() == null) {
            throw OrderRules.invalid("Every bundle needs a promotion, its revision, and its choices.");
        }
        return new BundleSelection(bundle.promotionId(), bundle.revision(), bundle.groups().stream().map(group -> {
            if (group == null || group.groupPosition() == null || group.items() == null) {
                throw OrderRules.invalid("Every bundle choice needs its group and items.");
            }
            return new BundleSelection.GroupSelection(group.groupPosition(), group.items().stream().map(item -> {
                if (item == null || item.quantity() == null) {
                    throw OrderRules.invalid("Every bundle item needs a product and a quantity.");
                }
                return new BundleSelection.ItemSelection(item.productId(), item.quantity(), item.note(),
                        item.modifierOptionIds());
            }).toList());
        }).toList());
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
