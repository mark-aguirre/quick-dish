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
        List<PublicPromotion> promotions,
        List<Category> categories) {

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
