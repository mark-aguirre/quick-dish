package ph.quickdish.api.diningtable;

import java.util.List;
import java.util.UUID;

/**
 * The customer-facing menu behind a table's scene token. It names the restaurant and table by display text only
 * (no ids), carries the {@code menuVersion} the PWA uses to detect a stale cart, and lists only what a customer can
 * order. Image URLs point at the product-image route of the same scene, never at storage. Prices are PHP centavos.
 */
public record PublicMenuView(
        Restaurant restaurant, Table table, Chair chair, long menuVersion, List<Category> categories) {

    public record Restaurant(String name, String slug) {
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
            List<ModifierGroup> modifierGroups) {
    }

    public record ModifierGroup(
            UUID id, String name, int minSelections, int maxSelections, boolean required, List<ModifierOption> options) {
    }

    public record ModifierOption(UUID id, String name, long priceDeltaCentavos) {
    }
}
