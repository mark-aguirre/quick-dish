package ph.quickdish.api.diningtable;

import java.util.List;
import java.util.UUID;
import ph.quickdish.api.promotion.PromotionQueryService.PublicPromotion;
import ph.quickdish.api.tenant.OrderingMode;

/**
 * The customer-facing menu behind a table's scene token. It names the restaurant and table by display text only
 * (no ids), carries the {@code menuVersion} the PWA uses to detect a stale cart, and lists only what a customer can
 * order. Image URLs point at the product-image route of the same scene, never at storage. Prices are PHP centavos.
 *
 * <p>{@code promotions} are the restaurant's deals a diner may be shown today, and a product's
 * {@code promotionBadges} are the short offer texts of the deals that cover it. Both are merchandising text only:
 * the server still prices every cart and order itself.
 */
public record PublicMenuView(
        Restaurant restaurant,
        Table table,
        Chair chair,
        long menuVersion,
        Ordering ordering,
        OrderingMode orderingMode,
        Hours hours,
        PublicTax tax,
        PublicPrivacyNotice privacy,
        List<PublicPromotion> promotions,
        List<Category> categories) {

    /**
     * The restaurant's privacy notice as a diner is shown it, carried inside the menu rather than on a route of its
     * own: a privacy feature that widened the unauthenticated surface would be self-defeating, and the notice is a
     * fact about the restaurant, which is what this payload already carries. It names no restaurant or table
     * identifier.
     *
     * @param noticeVersion the version of the text below. A claim's consent record names the version the diner was
     *        actually shown, so this value is sent back with the claim
     * @param publishedAt when the restaurant published it, or null when it has published none. Null never stops a
     *        claim: the diner is shown the same text, because refusing a statutory discount over a button the
     *        restaurant has not pressed would deny an entitlement to the exact people this notice is about
     * @param dpo null when the restaurant designated nobody, in which case the notice tells the diner to ask staff
     */
    public record PublicPrivacyNotice(String noticeVersion, java.time.Instant publishedAt, String controllerName,
            int retentionYears, PrivacyDpo dpo, List<PrivacySection> sections) {
        public PublicPrivacyNotice {
            sections = List.copyOf(sections);
        }
    }

    /** The officer a data subject contacts, as the Act requires the controller to publish it. */
    public record PrivacyDpo(String name, String email, String phone) {
    }

    /** One section of the notice: a heading, and the paragraphs under it. There is no markup in it. */
    public record PrivacySection(String heading, List<String> paragraphs) {
        public PrivacySection {
            paragraphs = List.copyOf(paragraphs);
        }
    }

    /** @param logoUrl the restaurant's logo on this same scene's product-image route, or null when it set none */
    public record Restaurant(String name, String slug, String logoUrl) {
    }

    /**
     * Whether the restaurant is taking new orders. The menu itself is never blocked: a diner reading it while the
     * kitchen catches up is the behaviour we want.
     *
     * @param message diner-safe text while ordering is paused, otherwise null
     */
    public record Ordering(boolean acceptingOrders, String message) {
    }

    /**
     * The restaurant's published hours for today only, in local Asia/Manila clock time. Informational: ordering
     * stops only when the restaurant pauses it.
     */
    public record Hours(String timeZone, boolean openNow, List<OpeningWindow> today) {
    }

    public record OpeningWindow(String opensAt, String closesAt) {
    }

    /**
     * What a diner has to be told about the prices, and nothing else of the restaurant's tax identity.
     *
     * @param vatRegistered false means the prices carry no VAT, so the breakdown must not claim they include it
     */
    public record PublicTax(boolean vatRegistered) {
    }

    public record Table(String label) {
    }

    public record Chair(String label) {
    }

    public record Category(UUID id, String name, List<Product> products) {
    }

    public record Product(
            UUID id,
            String name,
            String description,
            long priceCentavos,
            String currency,
            String imageUrl,
            Integer mostOrderedRank,
            boolean chefRecommended,
            List<String> promotionBadges,
            List<ModifierGroup> modifierGroups) {
    }

    public record ModifierGroup(
            UUID id, String name, int minSelections, int maxSelections, boolean required, List<ModifierOption> options) {
    }

    public record ModifierOption(UUID id, String name, long priceDeltaCentavos) {
    }
}
