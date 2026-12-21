package ph.quickdish.api.catalog;

import java.util.List;
import java.util.UUID;
import ph.quickdish.api.catalog.CatalogViews.CategoryView;
import ph.quickdish.api.catalog.CatalogViews.ModifierGroupView;
import ph.quickdish.api.catalog.CatalogViews.ModifierOptionView;
import ph.quickdish.api.catalog.CatalogViews.ProductView;

/** Maps entities to response DTOs. Pure functions, so every field mapping is unit-testable. */
final class CatalogMapper {
    private CatalogMapper() {
    }

    /**
     * @param stationName the name of the category's live station, or null when it has none; a category whose
     *        station has been removed reads as unassigned on both fields, so the view never names a station the
     *        restaurant no longer has
     */
    static CategoryView toView(Category category, String stationName) {
        return new CategoryView(category.getId(), category.getName(), category.getDisplayPosition(),
                category.isAvailable(), stationName == null ? null : category.getStationId(), stationName);
    }

    static ProductView toView(Product product, List<GroupNode> groups) {
        UUID imageId = product.getImageId();
        return new ProductView(product.getId(), product.getCategoryId(), product.getName(),
                product.getDescription(), product.getPriceCentavos(), CatalogViews.CURRENCY,
                product.getTaxTreatment(), product.isStatutoryDiscountEligible(),
                product.getDisplayPosition(), product.isAvailable(),
                product.isChefRecommended(CatalogTime.today()),
                product.getStockQuantity(), product.getLowStockThreshold(), product.isLowStock(),
                product.isSoldOut(), imageId,
                imageId == null ? null : ProductImageService.urlFor(imageId),
                product.isStationOverride(), product.getStationId(),
                groups.stream().map(CatalogMapper::toView).toList());
    }

    private static ModifierGroupView toView(GroupNode node) {
        ModifierGroup group = node.group();
        return new ModifierGroupView(group.getId(), group.getName(), group.getMinSelections(),
                group.getMaxSelections(), group.getMinSelections() >= 1, group.getDisplayPosition(),
                node.options().stream().map(CatalogMapper::toView).toList());
    }

    private static ModifierOptionView toView(ModifierOption option) {
        return new ModifierOptionView(option.getId(), option.getName(), option.getPriceDeltaCentavos(),
                option.getDisplayPosition(), option.isAvailable());
    }

    /** A live modifier group with its live options, both in display order. */
    record GroupNode(ModifierGroup group, List<ModifierOption> options) {
    }
}