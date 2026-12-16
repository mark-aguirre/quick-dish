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