package ph.quickdish.api.promotion;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.CatalogPricingService;
import ph.quickdish.api.catalog.OrderableProduct;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.BestEligibleDiscountSelector;
import ph.quickdish.api.discount.DiscountSelection;
import ph.quickdish.api.discount.SelectionInput;
import ph.quickdish.api.discount.ServiceCharge;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.ordering.OrderPricingService;
import ph.quickdish.api.ordering.PricedOrder;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.promotion.PromotionContext.BundleInstance;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.BundleGroup;
import ph.quickdish.api.promotion.PromotionDefinition.BundleGroupTarget;
import ph.quickdish.api.promotion.PromotionDefinition.BundleReward;
import ph.quickdish.api.promotion.PromotionDefinition.BuyXGetYReward;
import ph.quickdish.api.promotion.PromotionDefinition.Compliance;
import ph.quickdish.api.promotion.PromotionDefinition.FixedAmountReward;
import ph.quickdish.api.promotion.PromotionDefinition.FreeItemReward;
import ph.quickdish.api.promotion.PromotionDefinition.PercentageReward;
import ph.quickdish.api.promotion.PromotionDefinition.PermitRequirement;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionScope;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionWindow;
import ph.quickdish.api.promotion.PromotionDefinition.QualifierScope;
import ph.quickdish.api.promotion.PromotionDefinition.RecurringWindow;
import ph.quickdish.api.promotion.PromotionDefinition.Reward;
import ph.quickdish.api.promotion.PromotionDefinition.StackingPolicy;
import ph.quickdish.api.promotion.PromotionDefinition.Target;
import ph.quickdish.api.promotion.PromotionDefinition.TargetPurpose;
import ph.quickdish.api.promotion.PromotionDefinition.TargetType;
import ph.quickdish.api.promotion.PromotionDefinition.UsageLimits;
import ph.quickdish.api.promotion.PromotionEvaluation.CodeOutcome;
import ph.quickdish.api.promotion.PromotionEvaluation.ComponentAdjustment;
import ph.quickdish.api.promotion.PromotionQuoteRequests.QuoteRequest;
import ph.quickdish.api.promotion.PromotionQuoteViews.QuoteCodeView;
import ph.quickdish.api.promotion.PromotionQuoteViews.QuoteLineView;
import ph.quickdish.api.promotion.PromotionQuoteViews.QuotePromotionView;
import ph.quickdish.api.promotion.PromotionQuoteViews.QuoteRewardLineView;
import ph.quickdish.api.promotion.PromotionQuoteViews.QuoteView;
import ph.quickdish.api.promotion.PromotionQuoteViews.StatutoryComparisonView;
import ph.quickdish.api.tenant.RestaurantDirectory;

/**
 * The live promotions of one restaurant, read for a scene: the deals a diner may be shown with the menu, and the
 * advisory price of a cart.
 *
 * <p>The tenant always comes from a resolved scene token, never from request data, and only the currently published
 * revision of a {@code PUBLISHED} campaign is ever read. A draft, paused, archived, scheduled or ended campaign is
 * invisible here, and so is every usage counter, budget, permit record and internal identifier.
 */
@Service
public class PromotionQueryService {

    private static final String PESO_SIGN = "\u20B1";

    private static final Logger LOG = LoggerFactory.getLogger(PromotionQueryService.class);

    private final JdbcClient jdbc;
    private final OrderPricingService pricing;
    private final CatalogPricingService catalog;
    private final PromotionEngine engine;
    private final BestEligibleDiscountSelector selector;
    private final RestaurantDirectory restaurants;
    private final Clock clock;

    PromotionQueryService(JdbcClient jdbc, OrderPricingService pricing, CatalogPricingService catalog,
            PromotionEngine engine, BestEligibleDiscountSelector selector, RestaurantDirectory restaurants,
            Clock clock) {
        this.jdbc = jdbc;
        this.pricing = pricing;
        this.catalog = catalog;
        this.engine = engine;
        this.selector = selector;
        this.restaurants = restaurants;
        this.clock = clock;
    }

    /**
     * The deals of one table's restaurant that a diner may see with the menu right now, and the badge text of each
     * menu product they cover.
     *
     * <p>Only automatically applied campaigns are published. A promo-code campaign stays unlisted: its code may have
     * been handed to chosen diners, and QuickDish must not hand it to everyone who scans a QR code.
     *
     * <p>A campaign is listed when its overall window contains the current instant, its table targets allow this
     * table, and either it has no recurring windows or it has one on the current Manila day. {@code activeNow} says
     * whether it is inside its window at this instant, so a happy hour can be announced before it starts.
     *
     * @param menuItems the product and category ids of the published menu, in menu order
     */
    @Transactional(readOnly = true)
    public PublicDeals publicDeals(TenantId tenant, UUID tableId, List<MenuItem> menuItems) {
        Instant now = clock.instant();
        ZonedDateTime local = now.atZone(PromotionDefinition.MANILA);
        List<PromotionDefinition> listed = liveDefinitions(tenant, now).stream()
                .filter(definition -> definition.activationMode() == ActivationMode.AUTOMATIC)
                .filter(definition -> PromotionEngine.coversTable(definition, tableId))
                .filter(definition -> availableOn(definition, local.getDayOfWeek()))
                .toList();

        List<PublicPromotion> promotions = new ArrayList<>();
        Map<UUID, LinkedHashSet<String>> badges = new LinkedHashMap<>();
        StringBuilder state = new StringBuilder();
        for (PromotionDefinition definition : listed) {
            String offer = offer(definition);
            boolean activeNow = PromotionEngine.activeAt(definition, now);
            promotions.add(new PublicPromotion(definition.name(), definition.type(), offer, appliesTo(definition),
                    definition.minimumSpendCentavos(), maximumDiscountCentavos(definition), activeNow,
                    definition.window().endsAtExclusive(), windowsOn(definition, local.getDayOfWeek()),
                    bundle(definition, menuItems)));
            state.append(definition.promotionId()).append(':').append(definition.revisionNumber()).append(':')
                    .append(activeNow).append('\n');
            // An item reward badges only the dishes the campaign actually names. A free item or a Buy X Get Y that
            // qualifies on the whole order would otherwise mark every dish on the menu as giving an item away.
            if (!itemReward(definition) || appliesTo(definition) == PublicPromotionScope.SELECTED_ITEMS) {
                for (MenuItem item : menuItems) {
                    if (PromotionEngine.coversProduct(definition, item.productId(), item.categoryId())) {
                        badges.computeIfAbsent(item.productId(), ignored -> new LinkedHashSet<>()).add(offer);
                    }
                }
            }
        }
        Map<UUID, List<String>> badgesByProduct = new LinkedHashMap<>();
        badges.forEach((productId, labels) -> badgesByProduct.put(productId, List.copyOf(labels)));
        return new PublicDeals(promotions, badgesByProduct, state.toString());
    }

    /**
     * What the named cart would cost at this table right now, priced from the catalog and evaluated against the
     * restaurant's live promotions.
     *
     * <p>A quote is advisory: it creates no order, no reservation, no usage count and no analytics event, and it
     * reserves nothing for the diner. Checkout re-prices and re-evaluates from scratch.
     */
    @Transactional(readOnly = true)
    public QuoteView quote(TableResolution table, QuoteRequest request) {
        Instant now = clock.instant();
        List<PromotionDefinition> candidates = liveDefinitions(table.tenantId(), now);
        CheckoutItems chosen = request.toItems();
        BundleLines bundles = bundleLines(table.tenantId(), table.tableId(), candidates,
                request.checkedBundles(), chosen == null ? 0 : chosen.lines().size(), now);
        CheckoutItems cart = chosen == null ? new CheckoutItems(bundles.lines()) : chosen.plus(bundles.lines());
        PricedOrder priced = pricing.price(table, cart);
        PromotionContext context = new PromotionContext(table.tenantId(), now, PromotionContext.Channel.DINE_IN_QR,
                table.tableId(), priced.lines(), request.checkedPromoCode(),
                rewardProducts(table.tenantId(), candidates), bundles.instances());
        PromotionEvaluation evaluation = engine.evaluate(context, candidates);
        return view(context, priced, evaluation, candidates,
                statutoryComparison(context, evaluation, request.statutoryClaimIntent()),
                restaurants.serviceChargeRateBasisPoints(table.tenantId()));
    }

    /**
     * What each of the two lawful options would cost this cart, or null when the diner stated no claim intent.
     * The comparison runs the same {@link BestEligibleDiscountSelector} checkout runs, fed by
     * {@link SelectionInput#fromEvaluation} from the one evaluation this quote performed, so the recommendation
     * shown before checkout cannot differ from the selection made at it.
     *
     * <p>Nothing is stored: no claim, no selection row, no reservation, no usage count. A quote is advisory and
     * must never fail a cart, so any failure inside the comparison leaves the quote as the merchant-only answer
     * it returns today.
     */
    private StatutoryComparisonView statutoryComparison(PromotionContext context, PromotionEvaluation evaluation,
            StatutoryClaimType intent) {
        if (intent == null) {
            return null;
        }
        try {
            DiscountSelection selection = selector.select(
                    SelectionInput.fromEvaluation(context, evaluation, intent));
            long merchantPayable = selection.merchantCandidate().payableCentavos();
            long statutoryPayable = selection.statutoryCandidate().payableCentavos();
            return new StatutoryComparisonView(merchantPayable, statutoryPayable, selection.selectedOption(),
                    merchantPayable <= statutoryPayable, selection.excludedRewardLineCount());
        } catch (RuntimeException failure) {
            // The class names the defect without naming the campaign, the cart or the claimant, so a
            // NullPointerException is diagnosable here rather than logging "reason=null" and nothing else.
            LOG.warn("Advisory discount comparison skipped type={} reason={}",
                    failure.getClass().getSimpleName(), failure.getMessage());
            return null;
        }
    }

    /**
     * Every live definition of the restaurant whose overall window contains {@code now} and whose configured
     * redemption count and budget still have room for one more order. A campaign that has run out is invisible
     * here, so the menu, a quote and checkout all agree about it, and an entered code for it gets the same single
     * generic unavailable outcome as an unknown one.
     *
     * <p>Visible to the promotion module only; it must be called inside a transaction the caller already owns.
     */
    List<PromotionDefinition> liveDefinitions(TenantId tenant, Instant now) {
        UUID restaurantId = tenant.value();
        Map<RevisionKey, List<Target>> targets = targets(restaurantId);
        Map<RevisionKey, List<RecurringWindow>> schedules = schedules(restaurantId);
        Map<RevisionKey, List<BundleGroup>> bundleGroups = bundleGroups(restaurantId);
        return jdbc.sql("""
                select r.promotion_id, r.revision_number, r.name, r.promotion_type, r.activation_mode,
                       r.stacking_policy, r.priority, r.starts_at, r.ends_at, r.minimum_spend_centavos,
                       r.maximum_discount_centavos, r.percentage_basis_points, r.fixed_discount_centavos,
                       r.include_add_ons, r.maximum_redemptions, r.maximum_budget_centavos,
                       r.permit_requirement, r.permit_agency, r.permit_number, r.permit_valid_from,
                       r.permit_valid_until, r.buy_quantity, r.qualifier_scope, r.reward_quantity,
                       r.reward_product_id, r.reward_discount_basis_points, r.bundle_price_centavos,
                       c.normalized_code
                  from promotions p
                  join promotion_revisions r
                    on r.restaurant_id = p.restaurant_id and r.promotion_id = p.id
                   and r.revision_number = p.published_revision_number
                  left join promotion_codes c
                    on c.restaurant_id = r.restaurant_id and c.promotion_id = r.promotion_id
                   and c.revision_number = r.revision_number and c.active
                  left join promotion_usage_counters u
                    on u.restaurant_id = p.restaurant_id and u.promotion_id = p.id
                 where p.restaurant_id = :tenant and p.lifecycle = 'PUBLISHED'
                   and r.starts_at <= :now and r.ends_at > :now
                   and (r.maximum_redemptions is null
                        or coalesce(u.reserved_redemptions + u.redeemed_redemptions, 0) < r.maximum_redemptions)
                   and (r.maximum_budget_centavos is null
                        or coalesce(u.reserved_discount_centavos + u.redeemed_discount_centavos, 0)
                           < r.maximum_budget_centavos)
                 order by r.priority, r.promotion_id
                """)
                .param("tenant", restaurantId)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .query((row, number) -> definition(tenant, row, targets, schedules, bundleGroups))
                .list().stream()
                .filter(Objects::nonNull)
                .toList();
    }

    private PromotionDefinition definition(TenantId tenant, ResultSet row,
            Map<RevisionKey, List<Target>> targets, Map<RevisionKey, List<RecurringWindow>> schedules,
            Map<RevisionKey, List<BundleGroup>> bundleGroups) throws SQLException {
        UUID promotionId = row.getObject("promotion_id", UUID.class);
        int revisionNumber = row.getInt("revision_number");
        ActivationMode activation = ActivationMode.valueOf(row.getString("activation_mode"));
        String code = row.getString("normalized_code");
        if (activation == ActivationMode.PROMO_CODE && code == null) {
            // A published code campaign whose code row is no longer active cannot be entered; it is simply not live.
            return null;
        }
        RevisionKey key = new RevisionKey(promotionId, revisionNumber);
        PromotionType type = PromotionType.valueOf(row.getString("promotion_type"));
        List<BundleGroup> groups = bundleGroups.getOrDefault(key, List.of());
        if (type == PromotionType.BUNDLE && groups.isEmpty()) {
            // A bundle with no groups left to fill is nothing a diner could buy; it is simply not live.
            return null;
        }
        return new PromotionDefinition(tenant, promotionId, revisionNumber, row.getString("name"),
                type, activation, code,
                StackingPolicy.valueOf(row.getString("stacking_policy")), row.getInt("priority"),
                new PromotionWindow(row.getTimestamp("starts_at").toInstant(),
                        row.getTimestamp("ends_at").toInstant(), schedules.getOrDefault(key, List.of())),
                new PromotionScope(targets.getOrDefault(key, List.of()), row.getBoolean("include_add_ons")),
                row.getLong("minimum_spend_centavos"), reward(row, groups),
                new UsageLimits(nullableLong(row, "maximum_redemptions"),
                        nullableLong(row, "maximum_budget_centavos")),
                new Compliance(PermitRequirement.valueOf(row.getString("permit_requirement")),
                        row.getString("permit_agency"), row.getString("permit_number"),
                        row.getObject("permit_valid_from", LocalDate.class),
                        row.getObject("permit_valid_until", LocalDate.class)));
    }

    private static Reward reward(ResultSet row, List<BundleGroup> bundleGroups) throws SQLException {
        PromotionType type = PromotionType.valueOf(row.getString("promotion_type"));
        return switch (type) {
            case PERCENTAGE -> new PercentageReward(row.getInt("percentage_basis_points"),
                    nullableLong(row, "maximum_discount_centavos"));
            case FIXED_AMOUNT -> new FixedAmountReward(row.getLong("fixed_discount_centavos"));
            case BUY_X_GET_Y -> new BuyXGetYReward(row.getInt("buy_quantity"),
                    QualifierScope.valueOf(row.getString("qualifier_scope")), row.getInt("reward_quantity"),
                    row.getObject("reward_product_id", UUID.class),
                    row.getInt("reward_discount_basis_points"));
            case FREE_ITEM -> new FreeItemReward(row.getObject("reward_product_id", UUID.class),
                    row.getInt("reward_quantity"));
            case BUNDLE -> new BundleReward(row.getLong("bundle_price_centavos"), bundleGroups);
        };
    }

    /**
     * The groups of every published bundle revision of the restaurant, with the products and categories each
     * group allows, in the order the merchant arranged them.
     */
    private Map<RevisionKey, List<BundleGroup>> bundleGroups(UUID restaurantId) {
        Map<RevisionKey, Map<Integer, GroupRow>> rows = new LinkedHashMap<>();
        jdbc.sql("""
                select g.promotion_id, g.revision_number, g.position, g.name, g.required_quantity,
                       t.product_id, t.category_id
                  from promotion_bundle_groups g
                  join promotions p
                    on p.restaurant_id = g.restaurant_id and p.id = g.promotion_id
                   and p.published_revision_number = g.revision_number
                  left join promotion_bundle_group_targets t
                    on t.restaurant_id = g.restaurant_id and t.group_id = g.id
                 where g.restaurant_id = :tenant and p.lifecycle = 'PUBLISHED'
                 order by g.position, t.created_at, t.id
                """)
                .param("tenant", restaurantId)
                .query((row, number) -> {
                    RevisionKey key = new RevisionKey(row.getObject("promotion_id", UUID.class),
                            row.getInt("revision_number"));
                    String groupName = row.getString("name");
                    int requiredQuantity = row.getInt("required_quantity");
                    GroupRow group = rows.computeIfAbsent(key, ignored -> new LinkedHashMap<>())
                            .computeIfAbsent(row.getInt("position"), position ->
                                    new GroupRow(position, groupName, requiredQuantity, new ArrayList<>()));
                    UUID product = row.getObject("product_id", UUID.class);
                    UUID category = row.getObject("category_id", UUID.class);
                    if (product != null) {
                        group.targets().add(new BundleGroupTarget(TargetType.PRODUCT, product));
                    } else if (category != null) {
                        group.targets().add(new BundleGroupTarget(TargetType.CATEGORY, category));
                    }
                    return key;
                })
                .list();
        Map<RevisionKey, List<BundleGroup>> groups = new LinkedHashMap<>();
        rows.forEach((key, byPosition) -> {
            List<BundleGroup> revisionGroups = byPosition.values().stream()
                    .filter(group -> !group.targets().isEmpty())
                    .map(group -> new BundleGroup(group.position(), group.name(), group.requiredQuantity(),
                            group.targets()))
                    .toList();
            if (!revisionGroups.isEmpty()) {
                groups.put(key, revisionGroups);
            }
        });
        return groups;
    }

    /**
     * The order lines the diner's chosen bundles add, each validated against the campaign revision they name.
     *
     * <p>A bundle that is not published, not the revision the diner was shown, not running at this instant, or
     * not allowed at this table is refused, so a diner is never quietly charged the normal price for a bundle
     * they chose. Every group of the revision must be filled with exactly the number of units it requires, and
     * only with products that group allows. The chosen items are then priced from the catalog like any other
     * line.
     *
     * <p>Visible to the promotion module only; the caller must already own a transaction.
     *
     * @param firstLinePosition the position the first bundle line takes in the combined cart
     */
    BundleLines bundleLines(TenantId tenant, UUID tableId, List<PromotionDefinition> candidates,
            List<BundleSelection> selections, int firstLinePosition, Instant now) {
        if (selections.isEmpty()) {
            return new BundleLines(List.of(), List.of());
        }
        if (selections.size() > BundleSelection.MAX_BUNDLES) {
            throw invalid("An order may carry at most %d bundles.".formatted(BundleSelection.MAX_BUNDLES));
        }
        Map<UUID, OrderableProduct> products = catalog.orderableProducts(tenant, selections.stream()
                .flatMap(selection -> selection.groups().stream())
                .flatMap(group -> group.items().stream())
                .map(BundleSelection.ItemSelection::productId)
                .distinct()
                .toList());
        List<CheckoutItems.Line> lines = new ArrayList<>();
        List<BundleInstance> instances = new ArrayList<>();
        int position = firstLinePosition;
        for (BundleSelection selection : selections) {
            PromotionDefinition definition = liveBundle(candidates, selection, tableId, now);
            BundleReward bundle = (BundleReward) definition.reward();
            if (selection.groups().size() != bundle.groups().size()) {
                throw invalid("Fill every choice of this bundle, and no others.");
            }
            List<Integer> linePositions = new ArrayList<>();
            for (BundleGroup group : bundle.groups()) {
                BundleSelection.GroupSelection chosen = selected(selection, group);
                for (BundleSelection.ItemSelection item : chosen.items()) {
                    OrderableProduct product = products.get(item.productId());
                    if (product == null) {
                        throw unavailableBundle();
                    }
                    if (!PromotionEngine.groupAllows(group, product.id(), product.categoryId())) {
                        throw invalid("“%s” cannot be chosen for %s.".formatted(product.name(), group.name()));
                    }
                    lines.add(new CheckoutItems.Line(item.productId(), item.quantity(), item.note(),
                            item.modifierOptionIds()));
                    linePositions.add(position++);
                }
            }
            instances.add(new BundleInstance(UUID.randomUUID(), definition.promotionId(),
                    definition.revisionNumber(), definition.name(), bundle.bundlePriceCentavos(), linePositions));
        }
        return new BundleLines(lines, instances);
    }

    /** The live published bundle revision a selection names, or a refusal that discloses nothing about it. */
    private static PromotionDefinition liveBundle(List<PromotionDefinition> candidates, BundleSelection selection,
            UUID tableId, Instant now) {
        PromotionDefinition definition = candidates.stream()
                .filter(candidate -> candidate.promotionId().equals(selection.promotionId()))
                .findFirst()
                .orElseThrow(PromotionQueryService::unavailableBundle);
        if (definition.revisionNumber() != selection.revisionNumber()
                || !(definition.reward() instanceof BundleReward)
                || !PromotionEngine.activeAt(definition, now)
                || !PromotionEngine.coversTable(definition, tableId)) {
            throw unavailableBundle();
        }
        return definition;
    }

    /** What the diner chose for one group, which must be exactly the number of units the group requires. */
    private static BundleSelection.GroupSelection selected(BundleSelection selection, BundleGroup group) {
        List<BundleSelection.GroupSelection> chosen = selection.groups().stream()
                .filter(candidate -> candidate.groupPosition() == group.position())
                .toList();
        if (chosen.size() != 1) {
            throw invalid("Choose %s once.".formatted(group.name()));
        }
        BundleSelection.GroupSelection only = chosen.getFirst();
        if (only.totalQuantity() != group.requiredQuantity()) {
            throw invalid("%s needs exactly %d %s.".formatted(group.name(), group.requiredQuantity(),
                    group.requiredQuantity() == 1 ? "item" : "items"));
        }
        return only;
    }

    /**
     * The orderable state of every product the given campaigns may give as a reward, read from the catalog in the
     * caller's transaction. A product the restaurant no longer offers, or one in an unavailable category, is
     * absent, which is what makes that reward ineligible rather than free.
     *
     * <p>Visible to the promotion module only; the caller must already own a transaction.
     */
    Map<UUID, OrderableProduct> rewardProducts(TenantId tenant, List<PromotionDefinition> candidates) {
        List<UUID> productIds = candidates.stream()
                .map(PromotionEngine::rewardProductId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return productIds.isEmpty() ? Map.of() : catalog.orderableProducts(tenant, productIds);
    }

    private Map<RevisionKey, List<Target>> targets(UUID restaurantId) {
        Map<RevisionKey, List<Target>> targets = new LinkedHashMap<>();
        jdbc.sql("""
                select t.promotion_id, t.revision_number, t.purpose, t.product_id, t.category_id, t.table_id
                  from promotion_targets t
                  join promotions p
                    on p.restaurant_id = t.restaurant_id and p.id = t.promotion_id
                   and p.published_revision_number = t.revision_number
                 where t.restaurant_id = :tenant and p.lifecycle = 'PUBLISHED'
                 order by t.created_at, t.id
                """)
                .param("tenant", restaurantId)
                .query((row, number) -> {
                    UUID product = row.getObject("product_id", UUID.class);
                    UUID category = row.getObject("category_id", UUID.class);
                    UUID table = row.getObject("table_id", UUID.class);
                    TargetType type = product != null ? TargetType.PRODUCT
                            : category != null ? TargetType.CATEGORY : TargetType.TABLE;
                    UUID targetId = product != null ? product : category != null ? category : table;
                    return Map.entry(
                            new RevisionKey(row.getObject("promotion_id", UUID.class), row.getInt("revision_number")),
                            new Target(TargetPurpose.valueOf(row.getString("purpose")), type, targetId));
                })
                .list()
                .forEach(entry -> targets.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                        .add(entry.getValue()));
        return targets;
    }

    private Map<RevisionKey, List<RecurringWindow>> schedules(UUID restaurantId) {
        Map<RevisionKey, List<RecurringWindow>> schedules = new LinkedHashMap<>();
        jdbc.sql("""
                select s.promotion_id, s.revision_number, s.day_of_week, s.local_start_time, s.local_end_time
                  from promotion_schedules s
                  join promotions p
                    on p.restaurant_id = s.restaurant_id and p.id = s.promotion_id
                   and p.published_revision_number = s.revision_number
                 where s.restaurant_id = :tenant and p.lifecycle = 'PUBLISHED'
                 order by s.day_of_week, s.local_start_time, s.local_end_time
                """)
                .param("tenant", restaurantId)
                .query((row, number) -> Map.entry(
                        new RevisionKey(row.getObject("promotion_id", UUID.class), row.getInt("revision_number")),
                        new RecurringWindow(DayOfWeek.of(row.getInt("day_of_week")),
                                row.getObject("local_start_time", LocalTime.class),
                                row.getObject("local_end_time", LocalTime.class))))
                .list()
                .forEach(entry -> schedules.computeIfAbsent(entry.getKey(), ignored -> new ArrayList<>())
                        .add(entry.getValue()));
        return schedules;
    }

    private static QuoteView view(PromotionContext context, PricedOrder priced, PromotionEvaluation evaluation,
            List<PromotionDefinition> candidates, StatutoryComparisonView statutoryComparison,
            int serviceChargeRateBasisPoints) {
        Map<Integer, Long> discountByLine = new LinkedHashMap<>();
        for (ComponentAdjustment adjustment : evaluation.componentAdjustments()) {
            discountByLine.merge(adjustment.linePosition(), adjustment.discountCentavos(), Long::sum);
        }
        List<QuoteLineView> lines = new ArrayList<>();
        for (int position = 0; position < priced.lines().size(); position++) {
            PricedLine line = priced.lines().get(position);
            long discount = discountByLine.getOrDefault(position, 0L);
            lines.add(new QuoteLineView(position, line.lineTotalCentavos(), discount,
                    line.lineTotalCentavos() - discount));
        }
        Map<UUID, String> offers = new LinkedHashMap<>();
        candidates.forEach(definition -> offers.put(definition.promotionId(), offer(definition)));
        List<QuotePromotionView> promotions = evaluation.appliedPromotions().stream()
                .map(applied -> new QuotePromotionView(applied.name(), applied.type(), applied.activationMode(),
                        offers.get(applied.promotionId()), applied.discountCentavos()))
                .toList();
        List<QuoteRewardLineView> rewards = evaluation.rewardLines().stream()
                .map(reward -> new QuoteRewardLineView(reward.productId(), rewardName(context, reward.productId()),
                        reward.quantity(), reward.unitPriceCentavos(), reward.discountCentavos(),
                        reward.promotionName()))
                .toList();
        String appliedCode = evaluation.codeOutcome() == CodeOutcome.APPLIED ? context.normalizedCode() : null;
        long serviceCharge = ServiceCharge.on(evaluation.postPromotionSubtotalCentavos(),
                serviceChargeRateBasisPoints);
        return new QuoteView(evaluation.grossCentavos(), evaluation.merchantDiscountCentavos(),
                evaluation.postPromotionSubtotalCentavos(), serviceChargeRateBasisPoints, serviceCharge,
                Math.addExact(evaluation.postPromotionSubtotalCentavos(), serviceCharge),
                PromotionQuoteViews.CURRENCY, lines, promotions, rewards,
                new QuoteCodeView(evaluation.codeOutcome(), appliedCode), statutoryComparison);
    }

    private static boolean availableOn(PromotionDefinition definition, DayOfWeek day) {
        List<RecurringWindow> recurring = definition.window().recurringWindows();
        return recurring.isEmpty() || recurring.stream().anyMatch(window -> window.dayOfWeek() == day);
    }

    private static List<PublicPromotionWindow> windowsOn(PromotionDefinition definition, DayOfWeek day) {
        return definition.window().recurringWindows().stream()
                .filter(window -> window.dayOfWeek() == day)
                .sorted(Comparator.comparing(RecurringWindow::startsAtInclusive)
                        .thenComparing(RecurringWindow::endsAtExclusive))
                .map(window -> new PublicPromotionWindow(window.startsAtInclusive(), window.endsAtExclusive()))
                .toList();
    }

    private static PublicPromotionScope appliesTo(PromotionDefinition definition) {
        boolean selected = definition.scope().targets().stream()
                .anyMatch(target -> target.purpose() == TargetPurpose.INCLUDE
                        && (target.type() == TargetType.PRODUCT || target.type() == TargetType.CATEGORY));
        return selected ? PublicPromotionScope.SELECTED_ITEMS : PublicPromotionScope.ENTIRE_ORDER;
    }

    /**
     * Whether the campaign's reward is an item rather than an amount off the order. A bundle counts too: adding
     * one of its items to the cart on its own buys nothing, so its own groups, not a dish badge, are how a diner
     * takes it.
     */
    private static boolean itemReward(PromotionDefinition definition) {
        return definition.type() == PromotionType.BUY_X_GET_Y || definition.type() == PromotionType.FREE_ITEM
                || definition.type() == PromotionType.BUNDLE;
    }

    /**
     * The bundle a diner may fill, or null when the deal is not a bundle. Unlike every other deal, a bundle names
     * its campaign and published revision, because the diner's selection has to name them back: the server then
     * prices exactly the revision they were shown. Each group lists only the products of this published menu it
     * allows, so the client needs no category rules of its own, and a group the menu can no longer fill makes the
     * whole bundle unavailable rather than half buyable.
     */
    private static PublicPromotionBundle bundle(PromotionDefinition definition, List<MenuItem> menuItems) {
        if (!(definition.reward() instanceof BundleReward bundle)) {
            return null;
        }
        List<PublicPromotionBundleGroup> groups = new ArrayList<>();
        for (BundleGroup group : bundle.groups()) {
            List<UUID> productIds = menuItems.stream()
                    .filter(item -> PromotionEngine.groupAllows(group, item.productId(), item.categoryId()))
                    .map(MenuItem::productId)
                    .distinct()
                    .toList();
            if (productIds.isEmpty()) {
                return null;
            }
            groups.add(new PublicPromotionBundleGroup(group.position(), group.name(), group.requiredQuantity(),
                    productIds));
        }
        return new PublicPromotionBundle(definition.promotionId(), definition.revisionNumber(),
                bundle.bundlePriceCentavos(), groups);
    }

    private static Long maximumDiscountCentavos(PromotionDefinition definition) {
        return definition.reward() instanceof PercentageReward percentage
                ? percentage.maximumDiscountCentavos() : null;
    }

    /** The short customer-facing offer text of a reward, such as {@code 20% off} or {@code Buy 1 get 1 free}. */
    private static String offer(PromotionDefinition definition) {
        return switch (definition.reward()) {
            case PercentageReward percentage -> rate(percentage.basisPoints()) + "% off";
            case FixedAmountReward fixed -> pesos(fixed.discountCentavos()) + " off";
            case BuyXGetYReward buyXGetY -> buyXGetY.rewardDiscountBasisPoints() == 10_000
                    ? "Buy %d get %d free".formatted(buyXGetY.buyQuantity(), buyXGetY.rewardQuantity())
                    : "Buy %d get %d at %s%% off".formatted(buyXGetY.buyQuantity(), buyXGetY.rewardQuantity(),
                            rate(buyXGetY.rewardDiscountBasisPoints()));
            case FreeItemReward freeItem -> freeItem.quantity() == 1 ? "Free item"
                    : "%d free items".formatted(freeItem.quantity());
            case BundleReward bundle -> "Bundle for " + pesos(bundle.bundlePriceCentavos());
        };
    }

    /** The name of a reward product as the catalog currently offers it, or an empty label when it is gone. */
    private static String rewardName(PromotionContext context, UUID productId) {
        OrderableProduct product = context.rewardProducts().get(productId);
        return product == null ? "" : product.name();
    }

    private static String rate(int basisPoints) {
        return BigDecimal.valueOf(basisPoints, 2).stripTrailingZeros().toPlainString();
    }

    private static String pesos(long centavos) {
        long wholePesos = centavos / 100;
        long remainder = centavos % 100;
        return PESO_SIGN + (remainder == 0 ? String.format(Locale.ROOT, "%,d", wholePesos)
                : String.format(Locale.ROOT, "%,d.%02d", wholePesos, remainder));
    }

    private static Long nullableLong(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    /** One product of the published menu, with the category it is shown in. */
    public record MenuItem(UUID productId, UUID categoryId) {
    }

    /**
     * The deals of one scene: what to show, which products carry which badge text, and an opaque digest of the
     * promotion state behind both, so a cached menu is invalidated when a schedule or a revision changes.
     */
    public record PublicDeals(
            List<PublicPromotion> promotions,
            Map<UUID, List<String>> badgesByProduct,
            String stateDigest) {

        public PublicDeals {
            promotions = List.copyOf(promotions);
            badgesByProduct = Map.copyOf(badgesByProduct);
        }

        public List<String> badges(UUID productId) {
            return badgesByProduct.getOrDefault(productId, List.of());
        }
    }

    /**
     * One deal as a diner sees it. It carries no usage figure, budget or permit record, and no identifier except
     * the campaign and revision of a bundle, which a diner's selection has to name back.
     */
    public record PublicPromotion(
            String name,
            PromotionType type,
            String offer,
            PublicPromotionScope appliesTo,
            long minimumSpendCentavos,
            Long maximumDiscountCentavos,
            boolean activeNow,
            Instant endsAt,
            List<PublicPromotionWindow> windowsToday,
            PublicPromotionBundle bundle) {

        public PublicPromotion {
            windowsToday = List.copyOf(windowsToday);
        }
    }

    /** The groups of one published bundle and what it costs, as a diner fills it. */
    public record PublicPromotionBundle(
            UUID promotionId,
            int revision,
            long bundlePriceCentavos,
            List<PublicPromotionBundleGroup> groups) {

        public PublicPromotionBundle {
            groups = List.copyOf(groups);
        }
    }

    /** One choice of a bundle: its name, how many units it includes, and the menu products it allows. */
    public record PublicPromotionBundleGroup(
            int position,
            String name,
            int requiredQuantity,
            List<UUID> productIds) {

        public PublicPromotionBundleGroup {
            productIds = List.copyOf(productIds);
        }
    }

    /**
     * The order lines one or more chosen bundles add, and the bundle instances that own them.
     *
     * @param lines the chosen items, in the order the groups arrange them, to append to the diner's own items
     * @param instances one per bundle, naming the line positions it owns in the combined cart
     */
    record BundleLines(List<CheckoutItems.Line> lines, List<BundleInstance> instances) {

        BundleLines {
            lines = List.copyOf(lines);
            instances = List.copyOf(instances);
        }
    }

    /** One bundle group being assembled from its joined target rows. */
    private record GroupRow(int position, String name, int requiredQuantity, List<BundleGroupTarget> targets) {
    }

    private static ApiProblemException invalid(String detail) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, detail);
    }

    /**
     * The one answer an unusable bundle gets. It never says whether the campaign is unknown, another
     * restaurant's, newly revised, paused, out of hours, out of budget or not offered at this table.
     */
    private static ApiProblemException unavailableBundle() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This bundle is no longer available. Refresh the menu and choose it again.");
    }

    /** One of today's local Manila windows of a deal; the start is inclusive and the end exclusive. */
    public record PublicPromotionWindow(LocalTime startsAt, LocalTime endsAt) {
    }

    /** Whether a deal reduces the whole order or only the menu items it names. */
    public enum PublicPromotionScope {
        ENTIRE_ORDER,
        SELECTED_ITEMS
    }

    private record RevisionKey(UUID promotionId, int revisionNumber) {
    }
}
