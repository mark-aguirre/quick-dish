package ph.quickdish.api.catalog;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import ph.quickdish.api.catalog.CatalogRequests.ModifierGroupRequest;
import ph.quickdish.api.catalog.CatalogRequests.ModifierOptionRequest;
import ph.quickdish.api.catalog.CatalogRequests.ProductRequest;

/**
 * A product request after the rules that need no database have been applied: names trimmed and checked, selection
 * limits consistent, ids unique. Anything that needs the database (does the category exist, does the id belong to
 * this product) is checked by {@link CatalogService}.
 */
record ProductDraft(
        UUID categoryId,
        String name,
        String description,
        long priceCentavos,
        TaxTreatment taxTreatment,
        boolean statutoryDiscountEligible,
        int position,
        boolean available,
        boolean chefRecommended,
        Integer stockQuantity,
        Integer lowStockThreshold,
        UUID imageId,
        boolean stationOverride,
        UUID stationId,
        List<GroupDraft> groups) {

    record GroupDraft(UUID id, String name, int minSelections, int maxSelections, int position,
            List<OptionDraft> options) {
    }

    record OptionDraft(UUID id, String name, long priceDeltaCentavos, int position, boolean available) {
    }

    /**
     * Validates and normalizes the request.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException (400) when a rule is broken
     */
    static ProductDraft from(ProductRequest request) {
        Set<UUID> groupIds = new HashSet<>();
        Set<UUID> optionIds = new HashSet<>();
        List<GroupDraft> groups = request.modifierGroups().stream()
                .map(group -> group(group, groupIds, optionIds))
                .toList();
        if (request.lowStockThreshold() != null && request.stockQuantity() == null) {
            throw CatalogRules.invalid(
                    "lowStockThreshold needs a stockQuantity. Start tracking stock for this product first.");
        }
        boolean stationOverride = Boolean.TRUE.equals(request.stationOverride());
        if (request.stationId() != null && !stationOverride) {
            // The two fields answer different questions, so a station without the override is a request that
            // cannot be carried out rather than one to interpret: "follow the category" and "go to this station"
            // cannot both be true.
            throw CatalogRules.invalid("stationId may only be set when stationOverride is true.");
        }
        return new ProductDraft(
                request.categoryId(),
                CatalogRules.name(request.name(), "name", CatalogRules.PRODUCT_NAME_MAX),
                CatalogRules.description(request.description()),
                request.priceCentavos(),
                request.taxTreatment(),
                request.statutoryDiscountEligible(),
                request.position(),
                request.available(),
                request.chefRecommended(),
                request.stockQuantity(),
                request.lowStockThreshold(),
                request.imageId(),
                stationOverride,
                request.stationId(),
                groups);
    }

    private static GroupDraft group(ModifierGroupRequest group, Set<UUID> groupIds, Set<UUID> optionIds) {
        if (group.id() != null && !groupIds.add(group.id())) {
            throw CatalogRules.invalid("modifierGroups must not repeat a group id.");
        }
        int min = group.minSelections();
        int max = group.maxSelections();
        int optionCount = group.options().size();
        if (max < min) {
            throw CatalogRules.invalid("maxSelections must not be less than minSelections.");
        }
        if (min > optionCount) {
            throw CatalogRules.invalid("minSelections must not exceed the number of options in the group.");
        }
        List<OptionDraft> options = group.options().stream().map(option -> option(option, optionIds)).toList();
        return new GroupDraft(group.id(),
                CatalogRules.name(group.name(), "modifier group name", CatalogRules.MODIFIER_NAME_MAX),
                min, max, group.position(), options);
    }

    private static OptionDraft option(ModifierOptionRequest option, Set<UUID> optionIds) {
        if (option.id() != null && !optionIds.add(option.id())) {
            throw CatalogRules.invalid("options must not repeat an option id.");
        }
        return new OptionDraft(option.id(),
                CatalogRules.name(option.name(), "modifier option name", CatalogRules.MODIFIER_NAME_MAX),
                option.priceDeltaCentavos(), option.position(), option.available());
    }
}