package ph.quickdish.api.catalog;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.OrderableProduct.OrderableGroup;
import ph.quickdish.api.catalog.OrderableProduct.OrderableOption;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The narrow window through which ordering reads the catalog: for the products a customer asked for, what is
 * orderable right now and at what price. Entities and repositories stay private to this feature.
 *
 * <p>Every query is limited to the given restaurant, so another restaurant's product or option is simply absent. A
 * product is returned only when it, and its category, are available and not deleted. Its options are returned only
 * when they and their group are available and not deleted. The caller must already be inside its checkout
 * transaction ({@link Propagation#MANDATORY}): the catalog is read in the same transaction that stores the order, so
 * the prices charged are the ones read there and never a copy that came from the browser or an earlier request.
 * Before reading, it takes the restaurant's menu-version row in shared mode, the row every staff catalog write holds
 * exclusively, so one order is priced from one committed menu without checkouts waiting for each other.
 * This is not a staff use case; the caller resolved the restaurant itself (from a table's scene token).
 */
@Service
public class CatalogPricingService {

    private static final Comparator<ModifierGroup> GROUP_ORDER = Comparator
            .comparingInt(ModifierGroup::getDisplayPosition)
            .thenComparing(ModifierGroup::getCreatedAt)
            .thenComparing(ModifierGroup::getId);
    private static final Comparator<ModifierOption> OPTION_ORDER = Comparator
            .comparingInt(ModifierOption::getDisplayPosition)
            .thenComparing(ModifierOption::getCreatedAt)
            .thenComparing(ModifierOption::getId);

    private final CategoryRepository categories;
    private final ProductRepository products;
    private final ModifierGroupRepository groups;
    private final ModifierOptionRepository options;
    private final MenuVersions menuVersions;

    CatalogPricingService(CategoryRepository categories, ProductRepository products, ModifierGroupRepository groups,
            ModifierOptionRepository options, MenuVersions menuVersions) {
        this.categories = categories;
        this.products = products;
        this.groups = groups;
        this.options = options;
        this.menuVersions = menuVersions;
    }

    /**
     * @param productIds the distinct products named by the order
     * @return the orderable ones by id; products that are unknown, deleted, switched off, in an unavailable
     *         category, or belong to another restaurant are not in the map
     */
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Map<UUID, OrderableProduct> orderableProducts(TenantId tenant, Collection<UUID> productIds) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(productIds, "productIds");
        if (productIds.isEmpty()) {
            return Map.of();
        }
        UUID restaurant = tenant.value();
        // Staff catalog writes hold this row exclusively until they commit, so the reads below all see one committed
        // menu, and a write that commits mid-order waits for the order. Other checkouts share the lock.
        menuVersions.lockShared(tenant);
        List<Product> candidates =
                products.findByRestaurantIdAndIdInAndAvailableTrueAndDeletedAtIsNull(restaurant, productIds);
        Set<UUID> categoryIds = candidates.stream().map(Product::getCategoryId).collect(Collectors.toSet());
        Set<UUID> orderableCategories = categoryIds.isEmpty() ? Set.of()
                : categories.findByRestaurantIdAndIdInAndAvailableTrueAndDeletedAtIsNull(restaurant, categoryIds)
                        .stream().map(Category::getId).collect(Collectors.toSet());
        List<Product> orderable = candidates.stream()
                .filter(product -> orderableCategories.contains(product.getCategoryId())).toList();
        Map<UUID, List<OrderableGroup>> groupsByProduct = groupsOf(restaurant, orderable);

        Map<UUID, OrderableProduct> result = new LinkedHashMap<>();
        for (Product product : orderable) {
            result.put(product.getId(), new OrderableProduct(product.getId(), product.getCategoryId(),
                    product.getName(), product.getPriceCentavos(), product.getTaxTreatment(),
                    product.isStatutoryDiscountEligible(),
                    groupsByProduct.getOrDefault(product.getId(), List.of())));
        }
        return result;
    }

    private Map<UUID, List<OrderableGroup>> groupsOf(UUID restaurant, List<Product> orderable) {
        if (orderable.isEmpty()) {
            return Map.of();
        }
        List<ModifierGroup> liveGroups = groups.findByRestaurantIdAndProductIdInAndDeletedAtIsNull(restaurant,
                orderable.stream().map(Product::getId).toList());
        if (liveGroups.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<ModifierOption>> optionsByGroup = new HashMap<>();
        options.findByRestaurantIdAndGroupIdInAndDeletedAtIsNull(restaurant,
                liveGroups.stream().map(ModifierGroup::getId).toList())
                .stream().filter(ModifierOption::isAvailable)
                .forEach(option -> optionsByGroup.computeIfAbsent(option.getGroupId(), key -> new ArrayList<>())
                        .add(option));
        Map<UUID, List<OrderableGroup>> byProduct = new HashMap<>();
        liveGroups.stream().sorted(GROUP_ORDER).forEach(group -> {
            List<OrderableOption> groupOptions = optionsByGroup.getOrDefault(group.getId(), List.of()).stream()
                    .sorted(OPTION_ORDER)
                    .map(option -> new OrderableOption(option.getId(), option.getName(),
                            option.getPriceDeltaCentavos()))
                    .toList();
            byProduct.computeIfAbsent(group.getProductId(), key -> new ArrayList<>()).add(new OrderableGroup(
                    group.getId(), group.getName(), group.getMinSelections(), group.getMaxSelections(),
                    groupOptions));
        });
        return byProduct;
    }
}
