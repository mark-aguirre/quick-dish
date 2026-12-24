package ph.quickdish.api.offline;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.catalog.CatalogPricingService;
import ph.quickdish.api.catalog.CatalogService;
import ph.quickdish.api.catalog.OrderableProduct;
import ph.quickdish.api.catalog.PublishedMenu;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.offline.OfflineViews.CatalogSnapshotView;
import ph.quickdish.api.offline.OfflineViews.SnapshotCategory;
import ph.quickdish.api.offline.OfflineViews.SnapshotDocument;
import ph.quickdish.api.offline.OfflineViews.SnapshotModifierGroup;
import ph.quickdish.api.offline.OfflineViews.SnapshotModifierOption;
import ph.quickdish.api.offline.OfflineViews.SnapshotProduct;
import ph.quickdish.api.offline.OfflineViews.SnapshotPromotion;
import ph.quickdish.api.promotion.PromotionQueryService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Issues the catalog a terminal may trade from while it cannot reach the API, and says whether a version a queued
 * act names is still one the server stands behind.
 *
 * <p>The snapshot is a <em>numbered</em> document. The terminal keeps the number beside the catalog and sends it
 * with every act it queued, so the server can tell which prices an offline sale was taken at and refuse one priced
 * against a catalog it has since replaced. The version is counted per restaurant.
 *
 * <p>The signature is an HMAC over the document's digest under a key only this server holds, and only this server
 * verifies it: no verification key ships to a browser, so a tampered snapshot is caught at sync rather than
 * trusted at the till. The browser stores the digest, which is what it needs to say which copy it holds, and
 * nothing it stores would let it forge a different one.
 *
 * <p>Asking for the catalog is idempotent while the catalog has not moved: the document is built, digested and
 * compared with the live row, and an unchanged catalog answers with the version already issued. A changed one
 * retires that version and issues the next, which is how a price change invalidates what the terminals hold
 * without deleting the record that the old version existed — a sale may still name it.
 */
@Service
public class CatalogSnapshotService {

    private static final Logger LOG = LoggerFactory.getLogger(CatalogSnapshotService.class);
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Where a version a queued act names stands, which is what decides whether the act may be applied. */
    public enum SnapshotStatus {
        /** This server issued it and has not replaced it. */
        LIVE,
        /** It was issued, but a catalog change has retired it since. */
        RETIRED,
        /** This restaurant never issued it. */
        UNKNOWN
    }

    private final CatalogSnapshotRepository snapshots;
    private final CatalogService catalog;
    private final CatalogPricingService pricing;
    private final PromotionQueryService promotions;
    private final AuditTrail audit;
    private final Clock clock;
    private final byte[] signingKey;

    CatalogSnapshotService(CatalogSnapshotRepository snapshots, CatalogService catalog,
            CatalogPricingService pricing, PromotionQueryService promotions, OfflineProperties properties,
            AuditTrail audit, Clock clock) {
        this.snapshots = snapshots;
        this.catalog = catalog;
        this.pricing = pricing;
        this.promotions = promotions;
        this.audit = audit;
        this.clock = clock;
        this.signingKey = properties.signingKeyBytes();
        if (!properties.signingKeyConfigured()) {
            LOG.warn("No offline snapshot signing key is configured, so one was generated for this boot. "
                    + "A terminal holding a snapshot signed before a restart has to load the catalog again.");
        }
    }

    /**
     * The restaurant's live snapshot, issuing a new version when the catalog has moved since the last one.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException nothing of its own: a restaurant with an empty menu
     *         is given an empty document rather than a refusal, because a terminal still has to know that
     */
    @PreAuthorize("hasAuthority('PERM_OFFLINE_OPERATE')")
    @Transactional
    public CatalogSnapshotView current() {
        TenantId tenant = TenantContext.requireTenantId();
        SnapshotDocument document = document(tenant);
        String digest = digestOf(document);

        Optional<CatalogSnapshot> live = snapshots.lockLiveByRestaurantId(tenant.value());
        if (live.isPresent() && live.get().getDigest().equals(digest)) {
            // The catalog has not moved, so this is the same version the terminals already hold. Issuing a new
            // one per request would retire a snapshot every till is trading on.
            return view(live.get(), document);
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long version = snapshots.findFirstByRestaurantIdOrderByVersionDesc(tenant.value())
                .map(CatalogSnapshot::getVersion)
                .orElse(0L) + 1;
        live.ifPresent(stale -> {
            stale.retire(now);
            snapshots.saveAndFlush(stale);
        });
        CatalogSnapshot issued = snapshots.saveAndFlush(
                CatalogSnapshot.issued(tenant, version, digest, sign(digest), now));
        audit.record(AuditEvent.CATALOG_SNAPSHOT_ISSUED, tenant.value(), "Catalog snapshot " + version,
                AuditDetails.of(AuditEvent.CATALOG_SNAPSHOT_ISSUED)
                        .number("snapshotVersion", version)
                        .build());
        LOG.info("Catalog snapshot issued version={} menuVersion={}", version, document.menuVersion());
        return view(issued, document);
    }

    /**
     * Where one version stands, which the sync asks before it applies anything priced against it. A version whose
     * stored signature is not this server's own reads as {@code UNKNOWN}: the row may be this restaurant's, but
     * the document it stands for is not one this server will stand behind.
     */
    @Transactional(readOnly = true)
    public SnapshotStatus statusOf(TenantId tenant, long version) {
        Objects.requireNonNull(tenant, "tenant");
        return snapshots.findByRestaurantIdAndVersion(tenant.value(), version)
                .map(snapshot -> {
                    if (!signatureMatches(snapshot)) {
                        LOG.warn("A stored catalog snapshot does not carry this server's signature version={}",
                                version);
                        return SnapshotStatus.UNKNOWN;
                    }
                    return snapshot.live() ? SnapshotStatus.LIVE : SnapshotStatus.RETIRED;
                })
                .orElse(SnapshotStatus.UNKNOWN);
    }

    // ------------------------------------------------------------------------------------- the document

    /**
     * What the register may sell and at what price: the published menu, each dish's tax classification and
     * statutory eligibility, and the campaigns that were running when it was built. Nothing here is a price the
     * terminal may change — it is the figure the server will re-price the sale against when the act comes back.
     */
    private SnapshotDocument document(TenantId tenant) {
        PublishedMenu menu = catalog.getPublishedMenu(tenant);
        List<UUID> productIds = menu.categories().stream()
                .flatMap(category -> category.products().stream())
                .map(PublishedMenu.PublishedProduct::id)
                .toList();
        Map<UUID, OrderableProduct> orderable = pricing.orderableProducts(tenant, productIds);
        List<SnapshotCategory> categories = menu.categories().stream()
                .map(category -> new SnapshotCategory(category.id(), category.name(),
                        category.products().stream()
                                .map(product -> product(product, orderable.get(product.id())))
                                .toList()))
                .toList();
        List<PromotionQueryService.MenuItem> menuItems = menu.categories().stream()
                .flatMap(category -> category.products().stream()
                        .map(product -> new PromotionQueryService.MenuItem(product.id(), category.id())))
                .toList();
        // A counter sale belongs to no table, so the deals are read without one: a campaign targeted at certain
        // tables is not one a terminal may apply to a walk-in bill.
        List<SnapshotPromotion> deals = promotions.publicDeals(tenant, null, menuItems).promotions().stream()
                .map(promotion -> new SnapshotPromotion(promotion.name(), promotion.type().name(),
                        promotion.offer(), promotion.appliesTo().name(), promotion.activeNow(),
                        promotion.endsAt()))
                .toList();
        return new SnapshotDocument(menu.menuVersion(), categories, deals);
    }

    private static SnapshotProduct product(PublishedMenu.PublishedProduct product, OrderableProduct orderable) {
        // A product the pricing read no longer orderable keeps its menu facts and the launch defaults for the two
        // it cannot state, so the document never carries a tax treatment nobody computed.
        String taxTreatment = orderable == null ? "VATABLE" : orderable.taxTreatment().name();
        boolean statutoryEligible = orderable == null || orderable.statutoryDiscountEligible();
        return new SnapshotProduct(product.id(), product.name(), product.priceCentavos(), taxTreatment,
                statutoryEligible,
                product.modifierGroups().stream()
                        .map(group -> new SnapshotModifierGroup(group.id(), group.name(), group.minSelections(),
                                group.maxSelections(), group.required(),
                                group.options().stream()
                                        .map(option -> new SnapshotModifierOption(option.id(), option.name(),
                                                option.priceDeltaCentavos()))
                                        .toList()))
                        .toList());
    }

    // -------------------------------------------------------------------------------------- the signing

    /** The hex SHA-256 of the document as it is serialised, which is what the terminal stores beside it. */
    private static String digestOf(SnapshotDocument document) {
        try {
            byte[] bytes = JSON.writeValueAsString(document).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required to sign a catalog snapshot", e);
        }
    }

    /** The server's HMAC over the digest. It is stored, never sent, and never verified outside this server. */
    private String sign(String digest) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(signingKey, HMAC_ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(digest.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | java.security.InvalidKeyException e) {
            throw new IllegalStateException("The catalog snapshot could not be signed", e);
        }
    }

    private boolean signatureMatches(CatalogSnapshot snapshot) {
        return MessageDigest.isEqual(sign(snapshot.getDigest()).getBytes(StandardCharsets.UTF_8),
                snapshot.getSignature().getBytes(StandardCharsets.UTF_8));
    }

    private static CatalogSnapshotView view(CatalogSnapshot snapshot, SnapshotDocument document) {
        return new CatalogSnapshotView(snapshot.getVersion(), snapshot.getDigest(), snapshot.getIssuedAt(),
                document);
    }
}
