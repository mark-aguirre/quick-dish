package ph.quickdish.api.catalog;

import java.util.List;
import java.util.UUID;

/**
 * The customer-facing menu of one restaurant at one {@code menuVersion}: only available categories, products and
 * options, only products a customer can actually order, in display order. Prices are PHP centavos.
 */
public record PublishedMenu(long menuVersion, List<PublishedCategory> categories) {

    public record PublishedCategory(UUID id, String name, List<PublishedProduct> products) {
    }

    public record PublishedProduct(
            UUID id,
            String name,
            String description,
            long priceCentavos,
            String currency,
            String imageUrl,
            List<PublishedModifierGroup> modifierGroups) {
    }

    public record PublishedModifierGroup(
            UUID id,
            String name,
            int minSelections,
            int maxSelections,
            boolean required,
            List<PublishedModifierOption> options) {
    }

    public record PublishedModifierOption(UUID id, String name, long priceDeltaCentavos) {
    }
}