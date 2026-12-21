package ph.quickdish.api.catalog;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.catalog.CatalogMapper.GroupNode;
import ph.quickdish.api.catalog.CatalogRequests.CategoryRequest;
import ph.quickdish.api.catalog.CatalogRequests.ProductRequest;
import ph.quickdish.api.catalog.CatalogViews.CategoryView;
import ph.quickdish.api.catalog.CatalogViews.PageView;
import ph.quickdish.api.catalog.CatalogViews.ProductView;
import ph.quickdish.api.catalog.ProductDraft.GroupDraft;
import ph.quickdish.api.catalog.ProductDraft.OptionDraft;
import ph.quickdish.api.catalog.PublishedMenu.PublishedCategory;
import ph.quickdish.api.catalog.PublishedMenu.PublishedModifierGroup;
import ph.quickdish.api.catalog.PublishedMenu.PublishedModifierOption;
import ph.quickdish.api.catalog.PublishedMenu.PublishedProduct;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.StationQuery;

/**
 * Staff catalog use cases (categories, products, modifiers) and the customer-facing published menu.
 *
 * <p>Reading the catalog is {@code CATALOG_READ}, editing it is {@code CATALOG_WRITE}, and taking an item off the
 * menu for the night is {@code CATALOG_AVAILABILITY_WRITE}: the last is the floor's decision, not a menu edit, so a
 * role may hold it without being able to change a price. Every use case works only on the restaurant bound in
 * {@link TenantContext}; there is no parameter that selects another restaurant. Every mutation is one
 * transaction: it first takes the restaurant's menu-version lock ({@link MenuVersions#lock}), validates, applies the
 * change, records what it did in the audit trail, and, only if something really changed, raises the menu version as
 * its last step. A rejected, failed or no-op request therefore never changes the version and leaves no audit row,
 * and a failure after the increment rolls both back.
 */
@Service
public class CatalogService {
    private static final Sort DISPLAY_ORDER = Sort.by("displayPosition", "createdAt", "id");
    private static final int MOST_ORDERED_LIMIT = 5;

    private final CategoryRepository categories;
    private final ProductRepository products;
    private final ModifierGroupRepository groups;
    private final ModifierOptionRepository options;
    private final ProductImageService images;
    private final MenuVersions menuVersions;
    private final ProductPopularityRepository popularity;
    private final StationQuery stations;
    private final AuditTrail audit;

    CatalogService(CategoryRepository categories, ProductRepository products, ModifierGroupRepository groups,
            ModifierOptionRepository options, ProductImageService images, MenuVersions menuVersions,
            ProductPopularityRepository popularity, StationQuery stations, AuditTrail audit) {
        this.categories = categories;
        this.products = products;
        this.groups = groups;
        this.options = options;
        this.images = images;
        this.menuVersions = menuVersions;
        this.popularity = popularity;
        this.stations = stations;
        this.audit = audit;
    }

    // ------------------------------------------------------------------------------------ categories

    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @Transactional(readOnly = true)
    public PageView<CategoryView> listCategories(int page, int size) {
        TenantId tenant = TenantContext.requireTenantId();
        Page<Category> result = categories.findByRestaurantIdAndDeletedAtIsNull(tenant.value(), pageable(page, size));
        Map<UUID, String> names = stationNames(tenant, result.getContent());
        return new PageView<>(result.getContent().stream()
                .map(category -> CatalogMapper.toView(category, names.get(category.getStationId())))
                .toList(), page, size, result.getTotalElements(), result.getTotalPages());
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @Transactional(readOnly = true)
    public CategoryView getCategory(UUID id) {
        TenantId tenant = TenantContext.requireTenantId();
        return view(tenant, findCategory(tenant, id));
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @Transactional
    public CategoryView createCategory(CategoryRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        String name = CatalogRules.name(request.name(), "name", CatalogRules.CATEGORY_NAME_MAX);
        menuVersions.lock(tenant);
        String stationName = requireStation(tenant, request.stationId());
        Category category = categories.save(
                Category.create(tenant, name, request.position(), request.available(), request.stationId()));
        audit.record(AuditEvent.MENU_CATEGORY_CREATED, category.getId(), category.getName(), AuditDetails.NONE);
        menuVersions.bump(tenant);
        return CatalogMapper.toView(category, stationName);
    }

    /**
     * Replaces the category's fields with the request. It is not a patch: a {@code stationId} the request does not
     * name is cleared, so a write that means to keep the station must send it.
     */
    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @Transactional
    public CategoryView updateCategory(UUID id, CategoryRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        String name = CatalogRules.name(request.name(), "name", CatalogRules.CATEGORY_NAME_MAX);
        menuVersions.lock(tenant);
        Category category = findCategory(tenant, id);
        CategoryView before = view(tenant, category);
        String stationName = requireStation(tenant, request.stationId());
        category.update(name, request.position(), request.available(), request.stationId());
        CategoryView after = CatalogMapper.toView(category, stationName);
        if (!after.equals(before)) {
            audit.record(AuditEvent.MENU_CATEGORY_UPDATED, category.getId(), category.getName(),
                    AuditDetails.of(AuditEvent.MENU_CATEGORY_UPDATED)
                            .names("changedFields", AuditDetails.changedFieldNames(before, after))
                            .build());
            menuVersions.bump(tenant);
        }
        return after;
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @Transactional
    public void deleteCategory(UUID id) {
        TenantId tenant = TenantContext.requireTenantId();
        menuVersions.lock(tenant);
        Category category = findCategory(tenant, id);
        if (products.existsByRestaurantIdAndCategoryIdAndDeletedAtIsNull(tenant.value(), id)) {
            throw CatalogRules.conflict("The category still has products. Move or delete them first.");
        }
        category.softDelete();
        audit.record(AuditEvent.MENU_CATEGORY_DELETED, category.getId(), category.getName(), AuditDetails.NONE);
        menuVersions.bump(tenant);
    }

    // ------------------------------------------------------------------------------------- products

    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @Transactional(readOnly = true)
    public PageView<ProductView> listProducts(UUID categoryId, int page, int size) {
        TenantId tenant = TenantContext.requireTenantId();
        Pageable pageable = pageable(page, size);
        Page<Product> result = categoryId == null
                ? products.findByRestaurantIdAndDeletedAtIsNull(tenant.value(), pageable)
                : products.findByRestaurantIdAndCategoryIdAndDeletedAtIsNull(tenant.value(), categoryId, pageable);
        Map<UUID, List<GroupNode>> nodes = loadNodes(tenant, result.map(Product::getId).getContent());
        List<ProductView> items = result.getContent().stream()
                .map(product -> CatalogMapper.toView(product, nodes.getOrDefault(product.getId(), List.of())))
                .toList();
        return new PageView<>(items, page, size, result.getTotalElements(), result.getTotalPages());
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @Transactional(readOnly = true)
    public ProductView getProduct(UUID id) {
        TenantId tenant = TenantContext.requireTenantId();
        return view(tenant, findProduct(tenant, id));
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @Transactional
    public ProductView createProduct(ProductRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        ProductDraft draft = ProductDraft.from(request);
        menuVersions.lock(tenant);
        requireCategory(tenant, draft.categoryId());
        if (draft.imageId() != null) {
            requireAttachableImage(tenant, draft.imageId());
        }
        // The same gate a section's station goes through: another restaurant's station is refused exactly as an
        // unknown one is, so no id discloses whether it exists.
        requireStation(tenant, draft.stationId());
        Product product = products.save(Product.create(tenant, draft.categoryId(), draft.name(),
                draft.description(), draft.priceCentavos(), draft.taxTreatment(),
                draft.statutoryDiscountEligible(), draft.position(), draft.available(), draft.stockQuantity(),
                draft.lowStockThreshold(), draft.imageId(),
                draft.chefRecommended() ? CatalogTime.today() : null,
                draft.stationOverride(), draft.stationId()));
        List<GroupNode> nodes = syncModifiers(tenant, product, draft.groups());
        audit.record(AuditEvent.MENU_ITEM_CREATED, product.getId(), product.getName(),
                AuditDetails.of(AuditEvent.MENU_ITEM_CREATED)
                        .centavos("priceCentavos", product.getPriceCentavos())
                        .build());
        menuVersions.bump(tenant);
        return CatalogMapper.toView(product, nodes);
    }

    /**
     * Replaces the product's fields and modifier groups with the request. Existing groups and options are matched by
     * id and keep it; ones not listed are soft-deleted. A replaced image is released after the transaction commits.
     */
    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @Transactional
    public ProductView updateProduct(UUID id, ProductRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        ProductDraft draft = ProductDraft.from(request);
        menuVersions.lock(tenant);
        Product product = findProduct(tenant, id);
        ProductView before = view(tenant, product);
        UUID previousImage = product.getImageId();
        boolean imageChanged = !Objects.equals(previousImage, draft.imageId());
        if (!draft.categoryId().equals(product.getCategoryId())) {
            requireCategory(tenant, draft.categoryId());
        }
        if (imageChanged && draft.imageId() != null) {
            requireAttachableImage(tenant, draft.imageId());
        }
        if (!Objects.equals(draft.stationId(), product.getStationId())) {
            requireStation(tenant, draft.stationId());
        }

        product.update(draft.categoryId(), draft.name(), draft.description(), draft.priceCentavos(),
                draft.taxTreatment(), draft.statutoryDiscountEligible(), draft.position(), draft.available(),
                draft.stockQuantity(), draft.lowStockThreshold(), draft.imageId(),
                draft.chefRecommended() ? CatalogTime.today() : null,
                draft.stationOverride(), draft.stationId());
        List<GroupNode> nodes = syncModifiers(tenant, product, draft.groups());
        ProductView after = CatalogMapper.toView(product, nodes);
        if (after.equals(before)) {
            return after;
        }
        audit.record(AuditEvent.MENU_ITEM_UPDATED, product.getId(), product.getName(),
                AuditDetails.of(AuditEvent.MENU_ITEM_UPDATED)
                        .names("changedFields", AuditDetails.changedFieldNames(before, after))
                        .build());
        // Beside the update, and only when the price really moved: a price is the one field an owner, an auditor
        // and a diner all ask about by itself, and "it changed" is not the answer any of them needs.
        if (before.priceCentavos() != after.priceCentavos()) {
            audit.record(AuditEvent.MENU_PRICE_CHANGED, product.getId(), product.getName(),
                    AuditDetails.of(AuditEvent.MENU_PRICE_CHANGED)
                            .centavos("previousCentavos", before.priceCentavos())
                            .centavos("newCentavos", after.priceCentavos())
                            .build());
        }
        if (imageChanged) {
            products.saveAndFlush(product);
            if (previousImage != null) {
                images.release(tenant, previousImage);
            }
        }
        menuVersions.bump(tenant);
        return after;
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_AVAILABILITY_WRITE')")
    @Transactional
    public ProductView setAvailability(UUID id, boolean available) {
        TenantId tenant = TenantContext.requireTenantId();
        menuVersions.lock(tenant);
        Product product = findProduct(tenant, id);
        if (product.isAvailable() != available) {
            audit.record(AuditEvent.MENU_AVAILABILITY_CHANGED, product.getId(), product.getName(),
                    AuditDetails.of(AuditEvent.MENU_AVAILABILITY_CHANGED)
                            .flag("previousAvailability", product.isAvailable())
                            .flag("newAvailability", available)
                            .build());
            product.setAvailable(available);
            menuVersions.bump(tenant);
        }
        return view(tenant, product);
    }

    /**
     * Adds units to a product that already tracks stock, which is the quick action a restaurant uses when a dish
     * comes back. It runs under the same menu-version lock as every other catalog write, so it can never be lost
     * against a checkout decrementing the same row.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such product,
     *         {@code 409} when the product does not track stock or the result would pass the ceiling
     */
    @PreAuthorize("hasAuthority('PERM_CATALOG_AVAILABILITY_WRITE')")
    @Transactional
    public ProductView restock(UUID id, int addQuantity) {
        TenantId tenant = TenantContext.requireTenantId();
        if (addQuantity < 1 || addQuantity > CatalogRules.MAX_STOCK) {
            throw CatalogRules.invalid("addQuantity must be between 1 and %d.".formatted(CatalogRules.MAX_STOCK));
        }
        menuVersions.lock(tenant);
        Product product = findProduct(tenant, id);
        Integer current = product.getStockQuantity();
        if (current == null) {
            throw CatalogRules.conflict(
                    "This product does not track stock. Set a stock count on the product first.");
        }
        if (current + addQuantity > CatalogRules.MAX_STOCK) {
            throw CatalogRules.conflict("A product can hold at most %d units. Add fewer."
                    .formatted(CatalogRules.MAX_STOCK));
        }
        product.restock(addQuantity);
        audit.record(AuditEvent.MENU_STOCK_RESTOCKED, product.getId(), product.getName(),
                AuditDetails.of(AuditEvent.MENU_STOCK_RESTOCKED)
                        .number("stockQuantity", product.getStockQuantity())
                        .build());
        menuVersions.bump(tenant);
        return view(tenant, product);
    }

    @PreAuthorize("hasAuthority('PERM_CATALOG_WRITE')")
    @Transactional
    public void deleteProduct(UUID id) {
        TenantId tenant = TenantContext.requireTenantId();
        menuVersions.lock(tenant);
        Product product = findProduct(tenant, id);
        UUID previousImage = product.getImageId();
        loadNodes(tenant, List.of(id)).getOrDefault(id, List.of()).forEach(node -> {
            node.options().forEach(ModifierOption::softDelete);
            node.group().softDelete();
        });
        product.softDelete();
        audit.record(AuditEvent.MENU_ITEM_DELETED, product.getId(), product.getName(), AuditDetails.NONE);
        products.saveAndFlush(product);
        if (previousImage != null) {
            images.release(tenant, previousImage);
        }
        menuVersions.bump(tenant);
    }

    // ------------------------------------------------------------------------------- published menu

    /**
     * The menu a customer may order from, with the version it was read at. Only available categories, products and
     * options appear. A product is left out when a required group cannot be satisfied by its available options, or
     * when the restaurant tracks its stock and that stock has reached zero, and a category is left out when none of
     * its products remain. Both reads see one consistent snapshot.
     * This is not a staff use case, so it is open to callers that resolved the restaurant themselves (for example
     * from a table's scene token).
     */
    @PreAuthorize("permitAll()")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PublishedMenu getPublishedMenu(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        long version = menuVersions.current(tenant);
        List<Category> availableCategories =
                categories.findByRestaurantIdAndAvailableTrueAndDeletedAtIsNull(tenant.value(), DISPLAY_ORDER);
        List<Product> availableProducts =
                products.findByRestaurantIdAndAvailableTrueAndDeletedAtIsNull(tenant.value(), DISPLAY_ORDER);
        Map<UUID, List<GroupNode>> nodes = loadNodes(tenant, availableProducts.stream().map(Product::getId).toList());

        Map<UUID, List<PublishedProduct>> byCategory = new HashMap<>();
        for (Product product : availableProducts) {
            publishedProduct(product, nodes.getOrDefault(product.getId(), List.of()))
                    .ifPresent(published -> byCategory
                            .computeIfAbsent(product.getCategoryId(), key -> new ArrayList<>()).add(published));
        }
        List<UUID> eligibleProductIds = availableCategories.stream()
                .flatMap(category -> byCategory.getOrDefault(category.getId(), List.of()).stream())
                .map(PublishedProduct::id)
                .toList();
        List<UUID> popularProductIds = popularity.topProductIds(
                tenant.value(), eligibleProductIds, MOST_ORDERED_LIMIT);
        Map<UUID, Integer> ranks = new HashMap<>();
        for (int index = 0; index < popularProductIds.size(); index++) {
            ranks.put(popularProductIds.get(index), index + 1);
        }
        List<PublishedCategory> menu = availableCategories.stream()
                .filter(category -> byCategory.containsKey(category.getId()))
                .map(category -> new PublishedCategory(category.getId(), category.getName(),
                        byCategory.get(category.getId()).stream()
                                .map(product -> withRank(product, ranks.get(product.id())))
                                .toList()))
                .toList();
        return new PublishedMenu(version, menu);
    }

    private static PublishedProduct withRank(PublishedProduct product, Integer rank) {
        return new PublishedProduct(product.id(), product.name(), product.description(), product.priceCentavos(),
                product.currency(), product.imageId(), rank, product.chefRecommended(), product.modifierGroups());
    }

    private static Optional<PublishedProduct> publishedProduct(Product product, List<GroupNode> nodes) {
        if (product.isSoldOut()) {
            // A tracked product that has run out leaves the menu exactly as a switched-off one does, and comes back
            // the moment it is restocked. It is left out here rather than filtered earlier so it also drops its
            // category when it was the last product in it, which is what the unavailable path already does.
            return Optional.empty();
        }
        List<PublishedModifierGroup> publishedGroups = new ArrayList<>();
        for (GroupNode node : nodes) {
            ModifierGroup group = node.group();
            List<PublishedModifierOption> available = node.options().stream()
                    .filter(ModifierOption::isAvailable)
                    .map(option -> new PublishedModifierOption(option.getId(), option.getName(),
                            option.getPriceDeltaCentavos()))
                    .toList();
            if (available.size() < group.getMinSelections()) {
                return Optional.empty(); // a required choice nobody can make: not orderable
            }
            if (!available.isEmpty()) {
                publishedGroups.add(new PublishedModifierGroup(group.getId(), group.getName(),
                        group.getMinSelections(), group.getMaxSelections(), group.getMinSelections() >= 1,
                        available));
            }
        }
        UUID imageId = product.getImageId();
        return Optional.of(new PublishedProduct(product.getId(), product.getName(),
                product.getDescription(), product.getPriceCentavos(), CatalogViews.CURRENCY,
                imageId, null, product.isChefRecommended(CatalogTime.today()), List.copyOf(publishedGroups)));
    }

    // -------------------------------------------------------------------------------------- lookups

    /**
     * The live base prices of the products one promotion bundle group allows, named directly or through their
     * categories. A group that names nothing the restaurant still sells comes back empty, which is what makes
     * such a bundle impossible to publish. Ownership of the references is checked separately through
     * {@link #requirePromotionTargets(Collection, Collection)}.
     */
    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @Transactional(readOnly = true)
    public List<Long> promotionBundleGroupPrices(Collection<UUID> productIds, Collection<UUID> categoryIds) {
        TenantId tenant = TenantContext.requireTenantId();
        List<Long> prices = new ArrayList<>();
        for (UUID productId : productIds) {
            products.findByIdAndRestaurantIdAndDeletedAtIsNull(productId, tenant.value())
                    .ifPresent(product -> prices.add(product.getPriceCentavos()));
        }
        for (UUID categoryId : categoryIds) {
            products.findByRestaurantIdAndCategoryIdAndDeletedAtIsNull(tenant.value(), categoryId,
                            Pageable.unpaged())
                    .forEach(product -> prices.add(product.getPriceCentavos()));
        }
        return List.copyOf(prices);
    }

    /** Requires every promotion product/category target to belong to the signed-in restaurant. */
    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @Transactional(readOnly = true)
    public void requirePromotionTargets(Collection<UUID> productIds, Collection<UUID> categoryIds) {
        TenantId tenant = TenantContext.requireTenantId();
        boolean productsOwned = productIds.stream()
                .allMatch(id -> products.findByIdAndRestaurantIdAndDeletedAtIsNull(id, tenant.value()).isPresent());
        boolean categoriesOwned = categoryIds.stream()
                .allMatch(id -> categories.findByIdAndRestaurantIdAndDeletedAtIsNull(id, tenant.value()).isPresent());
        if (!productsOwned || !categoriesOwned) {
            throw CatalogRules.notFound("Promotion target");
        }
    }

    /**
     * Requires one promotion reward product to belong to the signed-in restaurant and to be giveable without the
     * diner choosing anything: a product with a required choice such as a size cannot be added to an order on
     * their behalf. A foreign or unknown product is the same not-found as any other promotion target.
     */
    @PreAuthorize("hasAuthority('PERM_CATALOG_READ')")
    @Transactional(readOnly = true)
    public void requirePromotionRewardProduct(UUID productId) {
        TenantId tenant = TenantContext.requireTenantId();
        Product product = products.findByIdAndRestaurantIdAndDeletedAtIsNull(productId, tenant.value())
                .orElseThrow(() -> CatalogRules.notFound("Promotion target"));
        boolean requiresChoice = groups
                .findByRestaurantIdAndProductIdInAndDeletedAtIsNull(tenant.value(), List.of(product.getId()))
                .stream().anyMatch(group -> group.getMinSelections() > 0);
        if (requiresChoice) {
            throw CatalogRules.invalid(
                    "A reward item cannot have a required choice. Pick a product with optional choices only.");
        }
    }

    private Category findCategory(TenantId tenant, UUID id) {
        return categories.findByIdAndRestaurantIdAndDeletedAtIsNull(id, tenant.value())
                .orElseThrow(() -> CatalogRules.notFound("Category"));
    }

    private CategoryView view(TenantId tenant, Category category) {
        return CatalogMapper.toView(category, category.getStationId() == null ? null
                : stations.liveStationName(tenant, category.getStationId()).orElse(null));
    }

    /**
     * The names of the stations this page of categories is routed to, by station id. A restaurant may hold at most
     * twelve live stations, so this asks the kitchen once per station a page actually names, never once per row.
     */
    private Map<UUID, String> stationNames(TenantId tenant, List<Category> page) {
        Map<UUID, String> names = new HashMap<>();
        page.stream().map(Category::getStationId).filter(Objects::nonNull).distinct()
                .forEach(stationId -> stations.liveStationName(tenant, stationId)
                        .ifPresent(name -> names.put(stationId, name)));
        return names;
    }

    /**
     * Requires a named station to be a live one of this restaurant and answers with its name, which is what the
     * category's own read returns. Another restaurant's station is refused exactly as an unknown one is, so no id
     * discloses whether it exists.
     *
     * @return the station's name, or null when the request names no station
     */
    private String requireStation(TenantId tenant, UUID stationId) {
        if (stationId == null) {
            return null;
        }
        return stations.liveStationName(tenant, stationId)
                .orElseThrow(() -> CatalogRules.invalid("stationId must name a station of this restaurant."));
    }

    private Product findProduct(TenantId tenant, UUID id) {
        return products.findByIdAndRestaurantIdAndDeletedAtIsNull(id, tenant.value())
                .orElseThrow(() -> CatalogRules.notFound("Product"));
    }

    private void requireCategory(TenantId tenant, UUID categoryId) {
        if (categories.findByIdAndRestaurantIdAndDeletedAtIsNull(categoryId, tenant.value()).isEmpty()) {
            throw CatalogRules.invalid("categoryId does not refer to a category of this restaurant.");
        }
    }

    private void requireAttachableImage(TenantId tenant, UUID imageId) {
        images.requireOwned(tenant, imageId);
        if (products.existsByRestaurantIdAndImageId(tenant.value(), imageId)) {
            throw CatalogRules.conflict("The image is already used by another product.");
        }
    }

    private ProductView view(TenantId tenant, Product product) {
        List<GroupNode> nodes = loadNodes(tenant, List.of(product.getId())).getOrDefault(product.getId(), List.of());
        return CatalogMapper.toView(product, nodes);
    }

    private static Pageable pageable(int page, int size) {
        if (page < 0 || size < 1 || size > CatalogRules.MAX_PAGE_SIZE) {
            throw CatalogRules.invalid("page must be 0 or more and size between 1 and %d."
                    .formatted(CatalogRules.MAX_PAGE_SIZE));
        }
        return PageRequest.of(page, size, DISPLAY_ORDER);
    }

    // --------------------------------------------------------------------------------- modifier tree

    /** Loads the live groups and options of the products in two queries, in display order. */
    private Map<UUID, List<GroupNode>> loadNodes(TenantId tenant, Collection<UUID> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        List<ModifierGroup> liveGroups =
                groups.findByRestaurantIdAndProductIdInAndDeletedAtIsNull(tenant.value(), productIds);
        Map<UUID, List<ModifierOption>> optionsByGroup = new HashMap<>();
        if (!liveGroups.isEmpty()) {
            options.findByRestaurantIdAndGroupIdInAndDeletedAtIsNull(tenant.value(),
                    liveGroups.stream().map(ModifierGroup::getId).toList())
                    .forEach(option -> optionsByGroup.computeIfAbsent(option.getGroupId(), key -> new ArrayList<>())
                            .add(option));
        }
        Map<UUID, List<GroupNode>> byProduct = new HashMap<>();
        for (ModifierGroup group : liveGroups) {
            List<ModifierOption> groupOptions = new ArrayList<>(optionsByGroup.getOrDefault(group.getId(), List.of()));
            groupOptions.sort(OPTION_ORDER);
            byProduct.computeIfAbsent(group.getProductId(), key -> new ArrayList<>())
                    .add(new GroupNode(group, groupOptions));
        }
        byProduct.values().forEach(nodes -> nodes.sort(Comparator.comparing(GroupNode::group, GROUP_ORDER)));
        return byProduct;
    }

    private static final Comparator<ModifierGroup> GROUP_ORDER = Comparator
            .comparingInt(ModifierGroup::getDisplayPosition)
            .thenComparing(ModifierGroup::getCreatedAt)
            .thenComparing(ModifierGroup::getId);
    private static final Comparator<ModifierOption> OPTION_ORDER = Comparator
            .comparingInt(ModifierOption::getDisplayPosition)
            .thenComparing(ModifierOption::getCreatedAt)
            .thenComparing(ModifierOption::getId);

    /**
     * Makes the product's live groups and options match the drafts. A draft with an id must name a live group (or
     * option) of this product; a draft without an id is created; live ones that no draft names are soft-deleted.
     */
    private List<GroupNode> syncModifiers(TenantId tenant, Product product, List<GroupDraft> drafts) {
        Map<UUID, ModifierGroup> existingGroups = new LinkedHashMap<>();
        Map<UUID, ModifierOption> existingOptions = new LinkedHashMap<>();
        loadNodes(tenant, List.of(product.getId())).getOrDefault(product.getId(), List.of()).forEach(node -> {
            existingGroups.put(node.group().getId(), node.group());
            node.options().forEach(option -> existingOptions.put(option.getId(), option));
        });

        Set<UUID> keptGroups = new HashSet<>();
        Set<UUID> keptOptions = new HashSet<>();
        List<GroupNode> result = new ArrayList<>();
        for (GroupDraft draft : drafts) {
            ModifierGroup group;
            if (draft.id() == null) {
                group = groups.save(ModifierGroup.create(tenant, product.getId(), draft.name(),
                        draft.minSelections(), draft.maxSelections(), draft.position()));
            } else {
                group = existingGroups.get(draft.id());
                if (group == null) {
                    throw CatalogRules.invalid("modifierGroups contains an id that is not a group of this product.");
                }
                group.update(draft.name(), draft.minSelections(), draft.maxSelections(), draft.position());
                keptGroups.add(group.getId());
            }
            List<ModifierOption> groupOptions = new ArrayList<>();
            for (OptionDraft optionDraft : draft.options()) {
                ModifierOption option;
                if (optionDraft.id() == null) {
                    option = options.save(ModifierOption.create(tenant, group.getId(), optionDraft.name(),
                            optionDraft.priceDeltaCentavos(), optionDraft.position(), optionDraft.available()));
                } else {
                    option = existingOptions.get(optionDraft.id());
                    if (option == null || !option.getGroupId().equals(group.getId())) {
                        throw CatalogRules.invalid("options contains an id that is not an option of this group.");
                    }
                    option.update(optionDraft.name(), optionDraft.priceDeltaCentavos(), optionDraft.position(),
                            optionDraft.available());
                    keptOptions.add(option.getId());
                }
                groupOptions.add(option);
            }
            groupOptions.sort(OPTION_ORDER);
            result.add(new GroupNode(group, groupOptions));
        }
        existingOptions.values().stream().filter(option -> !keptOptions.contains(option.getId()))
                .forEach(ModifierOption::softDelete);
        existingGroups.values().stream().filter(group -> !keptGroups.contains(group.getId()))
                .forEach(ModifierGroup::softDelete);
        result.sort(Comparator.comparing(GroupNode::group, GROUP_ORDER));
        return result;
    }
}
