package ph.quickdish.api.diningtable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ph.quickdish.api.catalog.CatalogService;
import ph.quickdish.api.catalog.ProductImageService;
import ph.quickdish.api.catalog.PublicImage;
import ph.quickdish.api.catalog.PublishedMenu;
import ph.quickdish.api.catalog.PublishedMenu.PublishedCategory;
import ph.quickdish.api.catalog.PublishedMenu.PublishedModifierGroup;
import ph.quickdish.api.catalog.PublishedMenu.PublishedProduct;
import ph.quickdish.api.promotion.PromotionQueryService;

/**
 * The customer's view of the catalog for one resolved table. Both use cases take the {@link TableResolution} that
 * {@link SceneTokenService#resolve} produced, so the restaurant always comes from the stored table row and never
 * from anything the browser sent.
 */
@Service
public class PublicMenuService {

    static final String PATH_PREFIX = "/api/public/v1/tables/";

    private static final int ETAG_DIGEST_HEX = 8;

    private final CatalogService catalog;
    private final ProductImageService images;
    private final PromotionQueryService promotions;

    PublicMenuService(CatalogService catalog, ProductImageService images, PromotionQueryService promotions) {
        this.catalog = catalog;
        this.images = images;
        this.promotions = promotions;
    }

    /** A menu together with the HTTP validator for it. */
    record PublicMenu(PublicMenuView view, String etag) {
    }

    /**
     * The available menu of the resolved table's restaurant at its current {@code menuVersion}, together with the
     * deals the restaurant is publishing to this table today.
     *
     * <p>The ETag is the menu version followed by a short digest of the restaurant name, slug and table label, the
     * merchandising flags of the listed products, and the live promotion state. The version moves only when the
     * catalog changes (reads never touch it), and the digest makes sure a renamed table or restaurant, and a
     * promotion that started, ended or was republished, are not answered with {@code 304} from a stale cache.
     * Promotions deliberately stay out of {@code menuVersion}: a cart is stale only when the catalog changed.
     *
     * @param scene the scene token text of this very request, used only to build same-scene image URLs
     */
    PublicMenu menu(TableResolution table, String scene) {
        PublishedMenu published = catalog.getPublishedMenu(table.tenantId());
        List<PromotionQueryService.MenuItem> items = published.categories().stream()
                .flatMap(category -> category.products().stream()
                        .map(product -> new PromotionQueryService.MenuItem(product.id(), category.id())))
                .toList();
        PromotionQueryService.PublicDeals deals = promotions.publicDeals(table.tenantId(), table.tableId(), items);
        PublicMenuView view = new PublicMenuView(
                new PublicMenuView.Restaurant(table.restaurantName(), table.restaurantSlug()),
                new PublicMenuView.Table(table.tableLabel()),
                new PublicMenuView.Chair(table.chairLabel()),
                published.menuVersion(),
                deals.promotions(),
                published.categories().stream().map(category -> category(category, scene, deals)).toList());
        return new PublicMenu(view, etag(published.menuVersion(), table, view, deals.stateDigest()));
    }

    /**
     * One image of the resolved table's restaurant. Another restaurant's image, or an unknown one, is empty.
     */
    Optional<PublicImage> image(TableResolution table, UUID imageId) {
        return images.openPublic(table.tenantId(), imageId);
    }

    private static PublicMenuView.Category category(PublishedCategory category, String scene,
            PromotionQueryService.PublicDeals deals) {
        return new PublicMenuView.Category(category.id(), category.name(),
                category.products().stream().map(product -> product(product, scene, deals)).toList());
    }

    private static PublicMenuView.Product product(PublishedProduct product, String scene,
            PromotionQueryService.PublicDeals deals) {
        return new PublicMenuView.Product(product.id(), product.name(), product.description(),
                product.priceCentavos(), product.currency(), imageUrl(scene, product.imageId()),
                product.mostOrderedRank(), product.chefRecommended(), deals.badges(product.id()),
                product.modifierGroups().stream().map(PublicMenuService::group).toList());
    }

    private static PublicMenuView.ModifierGroup group(PublishedModifierGroup group) {
        List<PublicMenuView.ModifierOption> options = group.options().stream()
                .map(option -> new PublicMenuView.ModifierOption(option.id(), option.name(),
                        option.priceDeltaCentavos()))
                .toList();
        return new PublicMenuView.ModifierGroup(group.id(), group.name(), group.minSelections(),
                group.maxSelections(), group.required(), options);
    }

    /** The URL of a product image, tied to the same scene as the menu that lists it. */
    static String imageUrl(String scene, UUID imageId) {
        return imageId == null ? null : PATH_PREFIX + scene + "/product-images/" + imageId;
    }

    private static String etag(long menuVersion, TableResolution table, PublicMenuView view, String promotionState) {
        StringBuilder identity = new StringBuilder(String.join("\0", table.restaurantName(), table.restaurantSlug(),
                table.tableLabel(), table.chairLabel(), promotionState));
        for (PublicMenuView.Category category : view.categories()) {
            for (PublicMenuView.Product product : category.products()) {
                if (product.mostOrderedRank() != null || product.chefRecommended()) {
                    identity.append('\0').append(product.id()).append(':')
                            .append(product.mostOrderedRank()).append(':').append(product.chefRecommended());
                }
            }
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(identity.toString().getBytes(StandardCharsets.UTF_8));
            return "\"" + menuVersion + "-" + HexFormat.of().formatHex(digest).substring(0, ETAG_DIGEST_HEX) + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
