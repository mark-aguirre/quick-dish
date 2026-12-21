package ph.quickdish.api.catalog;

import java.util.List;
import java.util.UUID;

/** Response bodies of the staff catalog API. Immutable, and never an entity. */
public final class CatalogViews {
    /** Prices are PHP; the currency is a constant of the API, not a stored value. */
    public static final String CURRENCY = "PHP";

    private CatalogViews() {
    }

    /**
     * A menu section. {@code stationId} and {@code stationName} are both null when the section prints on the
     * restaurant's default kitchen ticket, which includes a section whose station has since been removed.
     */
    public record CategoryView(UUID id, String name, int position, boolean available, UUID stationId,
            String stationName) {
    }

    /**
     * One menu item.
     *
     * @param stationOverride whether the item is routed somewhere else than its section. False follows the
     *        section, which is how every product behaved before routing existed
     * @param stationId the station the item overrides to, or null. Null with {@code stationOverride} true is the
     *        general kitchen ticket; null with it false means the item follows its section. The station's name is
     *        not carried here: a page of items is read without a per-row station lookup, so a client labels it
     *        from the station list it already holds
     */
    public record ProductView(
            UUID id,
            UUID categoryId,
            String name,
            String description,
            long priceCentavos,
            String currency,
            TaxTreatment taxTreatment,
            boolean statutoryDiscountEligible,
            int position,
            boolean available,
            boolean chefRecommended,
            Integer stockQuantity,
            Integer lowStockThreshold,
            boolean lowStock,
            boolean soldOut,
            UUID imageId,
            String imageUrl,
            boolean stationOverride,
            UUID stationId,
            List<ModifierGroupView> modifierGroups) {
    }

    public record ModifierGroupView(
            UUID id,
            String name,
            int minSelections,
            int maxSelections,
            boolean required,
            int position,
            List<ModifierOptionView> options) {
    }

    public record ModifierOptionView(UUID id, String name, long priceDeltaCentavos, int position,
            boolean available) {
    }

    /** An uploaded image: an application URL for later public menu use, never a storage key or credential. */
    public record ProductImageView(UUID id, String url, String contentType, long sizeBytes, int width, int height) {
    }

    /** One page of results in a fixed, documented order. */
    public record PageView<T>(List<T> items, int page, int size, long totalElements, int totalPages) {
    }
}