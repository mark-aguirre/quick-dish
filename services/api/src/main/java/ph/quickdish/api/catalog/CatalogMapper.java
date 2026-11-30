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

    static CategoryView toView(Category category) {
        return new CategoryView(category.getId(), category.getName(), category.getDisplayPosition(),
                category.isAvailable());
    }

    static ProductView toView(Product product, List<GroupNode> groups) {
        UUID imageId = product.getImageId();
        return new ProductView(product.getId(), product.getCategoryId(), product.getName(),
                product.getDescription(), product.getPriceCentavos(), CatalogViews.CURRENCY,
                product.getTaxTreatment(), product.isStatutoryDiscountEligible(),
                product.getDisplayPosition(), product.isAvailable(),
                product.isChefRecommended(CatalogTime.today()), imageId,
                imageId == null ? null : ProductImageService.urlFor(imageId),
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