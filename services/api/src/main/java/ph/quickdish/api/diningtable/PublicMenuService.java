package ph.quickdish.api.diningtable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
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
import ph.quickdish.api.privacy.PrivacyNotice;
import ph.quickdish.api.promotion.PromotionQueryService;
import ph.quickdish.api.tenant.OpeningHours;
import ph.quickdish.api.tenant.PrivacyPolicyStore;
import ph.quickdish.api.tenant.OrderingAvailability;
import ph.quickdish.api.tenant.OrderingMode;
import ph.quickdish.api.tenant.RestaurantDirectory;
import ph.quickdish.api.tenant.RestaurantDirectory.PublicProfile;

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
    private final RestaurantDirectory restaurants;
    private final Clock clock;

    PublicMenuService(CatalogService catalog, ProductImageService images, PromotionQueryService promotions,
            RestaurantDirectory restaurants, Clock clock) {
        this.catalog = catalog;
        this.images = images;
        this.promotions = promotions;
        this.restaurants = restaurants;
        this.clock = clock;
    }

    /** A menu together with the HTTP validator for it. */
    record PublicMenu(PublicMenuView view, String etag) {
    }

    /**
     * The available menu of the resolved table's restaurant at its current {@code menuVersion}, together with the
     * deals the restaurant is publishing to this table today.
     *
     * <p>The ETag is the menu version followed by a short digest of the restaurant name, slug, logo, ordering
     * switch, pause message and today's opening hours, the table and chair labels, the merchandising flags of the
     * listed products, and the live promotion state. The version moves only when the catalog changes (reads never
     * touch it), and the digest makes sure a renamed table or restaurant, a paused restaurant, and a promotion that
     * started, ended or was republished, are not answered with {@code 304} from a stale cache.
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
        PublicProfile profile = restaurants.findPublicProfile(table.tenantId(), clock.instant())
                .orElseGet(() -> new PublicProfile(table.restaurantName(), table.restaurantSlug(), null, true,
                        null, false, true, OrderingMode.PAY_PER_ORDER, List.of()));
        PublicMenuView view = new PublicMenuView(
                new PublicMenuView.Restaurant(profile.name(), profile.slug(),
                        imageUrl(scene, profile.logoImageId())),
                new PublicMenuView.Table(table.tableLabel()),
                new PublicMenuView.Chair(table.chairLabel()),
                published.menuVersion(),
                ordering(profile),
                profile.orderingMode(),
                new PublicMenuView.Hours(OpeningHours.TIME_ZONE, profile.openNow(),
                        profile.today().stream()
                                .map(window -> new PublicMenuView.OpeningWindow(window.opensAt(),
                                        window.closesAt()))
                                .toList()),
                new PublicMenuView.PublicTax(profile.vatRegistered()),
                privacyNotice(profile),
                deals.promotions(),
                published.categories().stream().map(category -> category(category, scene, deals)).toList());
        return new PublicMenu(view, etag(published.menuVersion(), table, view, deals.stateDigest(), profile));
    }

    /**
     * The restaurant's notice, rendered with its own name, officer block and retention period. It is rendered per
     * request from a shipped, versioned document, so the version a diner's consent record names can always be
     * reproduced from a build.
     */
    private static PublicMenuView.PublicPrivacyNotice privacyNotice(PublicProfile profile) {
        PrivacyNotice.Document document = PrivacyNotice.render(profile.privacy());
        PrivacyPolicyStore.DpoContact dpo = document.dpo();
        return new PublicMenuView.PublicPrivacyNotice(document.noticeVersion(), profile.privacy().publishedAt(),
                document.controllerName(), document.retentionYears(),
                dpo == null ? null : new PublicMenuView.PrivacyDpo(dpo.name(), dpo.email(), dpo.phone()),
                document.sections().stream()
                        .map(section -> new PublicMenuView.PrivacySection(section.heading(), section.paragraphs()))
                        .toList());
    }

    private static PublicMenuView.Ordering ordering(PublicProfile profile) {
        if (profile.acceptingOrders()) {
            return new PublicMenuView.Ordering(true, null);
        }
        String note = profile.pauseNote();
        return new PublicMenuView.Ordering(false,
                note == null || note.isBlank() ? OrderingAvailability.DEFAULT_MESSAGE : note);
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

    private static String etag(long menuVersion, TableResolution table, PublicMenuView view, String promotionState,
            PublicProfile profile) {
        StringBuilder identity = new StringBuilder(String.join("\0", profile.name(), profile.slug(),
                table.tableLabel(), table.chairLabel(), promotionState,
                // A pause, a reworded message, a new logo and an edit to today's hours all change what the diner
                // must see, so each one has to invalidate a cached menu.
                String.valueOf(profile.acceptingOrders()), String.valueOf(profile.pauseNote()),
                String.valueOf(profile.logoImageId()), String.valueOf(profile.today()),
                // A restaurant that switched to non-VAT changes what the price breakdown must say, so a cached
                // menu that still claims the prices include VAT cannot be answered with 304.
                String.valueOf(profile.vatRegistered()),
                // A restaurant that switched payment model changes which flow the diner's app renders, so a
                // cached menu that still leads into the old one cannot be answered with 304 either.
                String.valueOf(profile.orderingMode()),
                // Publishing the notice, editing the officer block or changing the retention period the notice
                // states all change what a diner must be shown before they hand over an ID. Without these lines a
                // published notice would be answered 304 for ever, and a stale cache is not something a diner can
                // fix by reloading - which is why a version mismatch on the way back in is recorded rather than
                // refused.
                String.valueOf(profile.privacy().publishedVersion()),
                String.valueOf(profile.privacy().publishedAt()),
                String.valueOf(profile.privacy().dpo()),
                String.valueOf(profile.privacy().claimEvidenceRetentionDays())));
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
