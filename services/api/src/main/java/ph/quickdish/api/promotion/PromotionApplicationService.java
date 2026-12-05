package ph.quickdish.api.promotion;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.OrderableProduct;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.ordering.PricedOrder;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.promotion.PromotionContext.BundleInstance;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionEvaluation.AppliedPromotion;
import ph.quickdish.api.promotion.PromotionEvaluation.CodeOutcome;
import ph.quickdish.api.promotion.PromotionEvaluation.ComponentAdjustment;
import ph.quickdish.api.promotion.PromotionEvaluation.RewardLine;
import ph.quickdish.api.promotion.PromotionReservationService.ReservedPromotion;

/**
 * The checkout side of merchant promotions: what the restaurant's live campaigns do to one trusted priced order,
 * and the immutable record of that decision.
 *
 * <p>Evaluation and storage are deliberately separate calls. Checkout prices the catalog lines, evaluates once, and
 * stores the order, its line snapshots, these applications and its calculation in one transaction; an idempotent
 * replay of the same request returns the stored order and never evaluates again. Nothing here reads a campaign
 * after the order exists, so a later edit, pause, schedule change or archive cannot move a placed order's amounts.
 *
 * <p>Storing the applications also takes the redemption count and budget they need
 * ({@link PromotionReservationService}), in the same transaction, so a campaign can never be sold past its
 * configured limit. A checkout that cannot get that capacity is refused before any payment provider is called.
 */
@Service
public class PromotionApplicationService {

    /** The reservation state and reason that prove a campaign's discount was never granted. */
    private static final String SUPERSEDED_STATE = "RELEASED";
    private static final String SUPERSEDED_REASON = "SUPERSEDED";

    private final PromotionQueryService promotions;
    private final PromotionEngine engine;
    private final PromotionReservationService reservations;
    private final OrderPromotionApplicationRepository applications;
    private final OrderPromotionAdjustmentRepository adjustments;
    private final JdbcClient jdbc;

    PromotionApplicationService(PromotionQueryService promotions, PromotionEngine engine,
            PromotionReservationService reservations, OrderPromotionApplicationRepository applications,
            OrderPromotionAdjustmentRepository adjustments, JdbcClient jdbc) {
        this.promotions = promotions;
        this.engine = engine;
        this.reservations = reservations;
        this.applications = applications;
        this.adjustments = adjustments;
        this.jdbc = jdbc;
    }

    /**
     * The cart to price: the lines the diner chose, plus the lines the bundles they filled add. Each bundle is
     * validated against the published revision it names, so a stale, foreign, paused, out-of-hours or wrongly
     * filled bundle is refused before anything is priced or stored.
     *
     * @param bundles the bundles of the request, which may be empty
     */
    @Transactional(readOnly = true)
    public OrderBundles bundleCart(TenantId tenant, UUID tableId, CheckoutItems items,
            List<BundleSelection> bundles, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tableId, "tableId");
        Objects.requireNonNull(now, "now");
        if (bundles.isEmpty()) {
            return new OrderBundles(Objects.requireNonNull(items, "items"), List.of());
        }
        int chosenLines = items == null ? 0 : items.lines().size();
        PromotionQueryService.BundleLines lines = promotions.bundleLines(tenant, tableId,
                promotions.liveDefinitions(tenant, now), bundles, chosenLines, now);
        return new OrderBundles(items == null ? new CheckoutItems(lines.lines()) : items.plus(lines.lines()),
                lines.instances());
    }

    /**
     * What the restaurant's live promotions take off this priced order at this table and instant. It stores
     * nothing, counts nothing and reserves nothing.
     *
     * @param promoCode the one code the diner entered, or null; it is normalised here and an unknown, foreign,
     *        expired, paused or ineligible code only produces an outcome, never a failure
     */
    @Transactional(readOnly = true)
    public OrderPromotions evaluate(TenantId tenant, UUID tableId, PricedOrder priced, String promoCode,
            Instant now) {
        return evaluate(tenant, tableId, priced, promoCode, List.of(), now);
    }

    /**
     * The same evaluation for an order that carries bundles: every bundle instance prices the lines it owns down
     * to its published fixed price, and the diner's selected modifiers stay payable on top of it.
     */
    @Transactional(readOnly = true)
    public OrderPromotions evaluate(TenantId tenant, UUID tableId, PricedOrder priced, String promoCode,
            List<BundleInstance> bundles, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tableId, "tableId");
        Objects.requireNonNull(priced, "priced");
        Objects.requireNonNull(bundles, "bundles");
        Objects.requireNonNull(now, "now");
        List<PromotionDefinition> candidates = promotions.liveDefinitions(tenant, now);
        PromotionContext context = new PromotionContext(tenant, now, PromotionContext.Channel.DINE_IN_QR, tableId,
                priced.lines(), promoCode, promotions.rewardProducts(tenant, candidates), bundles);
        PromotionEvaluation evaluation = engine.evaluate(context, candidates);
        List<RewardOrderLine> rewardLines = rewardLines(context, evaluation);
        return new OrderPromotions(PromotionPolicy.VERSION, evaluation.grossCentavos(),
                evaluation.merchantDiscountCentavos(), evaluation.postPromotionSubtotalCentavos(),
                lineDiscounts(priced.lines().size() + rewardLines.size(), evaluation), rewardLines,
                evaluation.appliedPromotions(), evaluation.componentAdjustments(), evaluation.codeOutcome(),
                evaluation.codeOutcome() == CodeOutcome.APPLIED ? context.normalizedCode() : null);
    }

    /**
     * Stores the applications and component adjustments of one new order. It must run inside the checkout
     * transaction, so the lines, the promotions and the calculation can only exist together.
     *
     * @param orderItemIds the stored line identifiers, in line position order
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(TenantId tenant, UUID orderId, OrderPromotions applied, List<UUID> orderItemIds,
            Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(applied, "applied");
        Objects.requireNonNull(orderItemIds, "orderItemIds");
        if (applied.promotions().isEmpty()) {
            return;
        }
        Map<UUID, UUID> applicationIds = new LinkedHashMap<>();
        List<ReservedPromotion> reserved = new ArrayList<>(applied.promotions().size());
        int position = 0;
        for (AppliedPromotion promotion : applied.promotions()) {
            // Flushed, because the capacity holds below are written straight to the database and point at these
            // rows. The reconciliation of applications and adjustments is checked at commit, not here.
            OrderPromotionApplication application = applications.saveAndFlush(new OrderPromotionApplication(tenant,
                    orderId, position++, promotion, applied.appliedCode(), now));
            applicationIds.put(promotion.promotionId(), application.getId());
            reserved.add(new ReservedPromotion(promotion.promotionId(), promotion.revisionNumber(),
                    application.getId(), promotion.discountCentavos()));
        }
        reservations.reserve(tenant, orderId, reserved, now);
        for (ComponentAdjustment adjustment : applied.adjustments()) {
            UUID applicationId = applicationIds.get(adjustment.promotionId());
            if (applicationId == null) {
                throw new IllegalStateException("A promotion adjustment has no stored application");
            }
            adjustments.save(new OrderPromotionAdjustment(tenant, orderId, applicationId,
                    orderItemIds.get(adjustment.linePosition()), adjustment.componentType(),
                    adjustment.componentId(), adjustment.discountCentavos(), now));
        }
    }

    /**
     * The merchant promotions one order carries, as it was sold, in the order they were applied, each saying
     * whether its discount was actually granted. A campaign whose hold was released as {@code SUPERSEDED} was
     * recognised and then bettered by the statutory benefit, so it is still listed and marked not granted.
     *
     * <p>The reservation is left-joined, not inner-joined: a missing reservation row yields {@code granted = true},
     * the conservative reading, since only an explicit {@code SUPERSEDED} release proves a discount was not given.
     */
    @Transactional(readOnly = true)
    public List<OrderPromotionView> findForOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return jdbc.sql("""
                select a.name, a.promotion_type, a.activation_mode, a.discount_centavos,
                       r.state, r.release_reason
                  from order_promotion_applications a
                  left join promotion_reservations r
                    on r.restaurant_id = a.restaurant_id and r.order_id = a.order_id
                       and r.application_id = a.id
                 where a.restaurant_id = :tenant and a.order_id = :orderId
                 order by a.position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((row, number) -> new OrderPromotionView(row.getString("name"),
                        PromotionType.valueOf(row.getString("promotion_type")),
                        ActivationMode.valueOf(row.getString("activation_mode")),
                        row.getLong("discount_centavos"),
                        !(SUPERSEDED_STATE.equals(row.getString("state"))
                                && SUPERSEDED_REASON.equals(row.getString("release_reason")))))
                .list();
    }

    private static List<Long> lineDiscounts(int lineCount, PromotionEvaluation evaluation) {
        List<Long> discounts = new ArrayList<>(lineCount);
        for (int position = 0; position < lineCount; position++) {
            discounts.add(0L);
        }
        for (ComponentAdjustment adjustment : evaluation.componentAdjustments()) {
            int position = adjustment.linePosition();
            discounts.set(position, discounts.get(position) + adjustment.discountCentavos());
        }
        return discounts;
    }

    /**
     * The lines an item reward added, priced from the same trusted catalog read the evaluation used. They sit
     * after every line the diner chose, in the order the promotions added them, and they carry the campaign that
     * gave them so the order, the kitchen and the diner all name the same offer.
     */
    private static List<RewardOrderLine> rewardLines(PromotionContext context, PromotionEvaluation evaluation) {
        List<RewardOrderLine> lines = new ArrayList<>(evaluation.rewardLines().size());
        for (RewardLine reward : evaluation.rewardLines()) {
            OrderableProduct product = context.rewardProducts().get(reward.productId());
            if (product == null) {
                throw new IllegalStateException("A promotion reward line names a product that was not priced");
            }
            lines.add(new RewardOrderLine(new PricedLine(product.id(), product.categoryId(), product.name(),
                    product.priceCentavos(), product.taxTreatment(), product.statutoryDiscountEligible(),
                    reward.quantity(), null, List.of(), reward.grossCentavos()),
                    reward.sourcePromotionId(), reward.promotionName()));
        }
        return lines;
    }

    /**
     * The merchant layer of one order: the trusted catalog gross, what the promotions took off it in total and per
     * line, which promotions did it, and what became of an entered code.
     *
     * @param lineDiscountCentavos one amount per priced line, in line position order
     * @param appliedCode the normalised code, present only when a code was actually applied
     */
    public record OrderPromotions(
            String policyVersion,
            long grossCentavos,
            long merchantDiscountCentavos,
            long postPromotionGrossCentavos,
            List<Long> lineDiscountCentavos,
            List<RewardOrderLine> rewardLines,
            List<AppliedPromotion> promotions,
            List<ComponentAdjustment> adjustments,
            CodeOutcome codeOutcome,
            String appliedCode) {

        public OrderPromotions {
            Objects.requireNonNull(policyVersion, "policyVersion");
            Objects.requireNonNull(codeOutcome, "codeOutcome");
            lineDiscountCentavos = List.copyOf(lineDiscountCentavos);
            rewardLines = List.copyOf(rewardLines);
            promotions = List.copyOf(promotions);
            adjustments = List.copyOf(adjustments);
            if (grossCentavos - merchantDiscountCentavos != postPromotionGrossCentavos) {
                throw new IllegalArgumentException("Merchant promotion amounts must reconcile");
            }
        }

        /** The merchant discount of one line, or zero when no promotion reduced it. */
        public long lineDiscountCentavos(int position) {
            return lineDiscountCentavos.get(position);
        }

        /** The reward lines to store with the order, in line position order after the customer's own lines. */
        public List<PricedLine> rewardPricedLines() {
            return rewardLines.stream().map(RewardOrderLine::line).toList();
        }
    }

    /**
     * The cart to price and the bundles it carries.
     *
     * @param items the diner's own lines followed by the lines their bundles add, which is the order the stored
     *        line positions, the promotion adjustments and the bundle instances all use
     * @param instances one per bundle, naming the line positions it owns
     */
    public record OrderBundles(CheckoutItems items, List<BundleInstance> instances) {

        public OrderBundles {
            Objects.requireNonNull(items, "items");
            instances = List.copyOf(instances);
        }

        /** The bundle that owns one line, or null when the diner chose the line outside any bundle. */
        public BundleInstance bundleOf(int linePosition) {
            return instances.stream()
                    .filter(instance -> instance.linePositions().contains(linePosition))
                    .findFirst()
                    .orElse(null);
        }
    }

    /**
     * One line a merchant promotion added to the order, priced from the catalog like any other line.
     *
     * @param promotionName the campaign name as published, which the line keeps for the diner, the staff and the
     *        kitchen even after the campaign is renamed or archived
     */
    public record RewardOrderLine(PricedLine line, UUID promotionId, String promotionName) {

        public RewardOrderLine {
            Objects.requireNonNull(line, "line");
            Objects.requireNonNull(promotionId, "promotionId");
            Objects.requireNonNull(promotionName, "promotionName");
        }
    }

    /**
     * One applied merchant promotion as a stored order carries it; it names no campaign identifier.
     *
     * @param granted false exactly when the statutory benefit was selected instead of this campaign, so its
     *        discount was never given
     */
    public record OrderPromotionView(String name, PromotionType type, ActivationMode activationMode,
            long discountCentavos, boolean granted) {
    }
}
