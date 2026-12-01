package ph.quickdish.api.promotion;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.PricedOrder;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionEvaluation.AppliedPromotion;
import ph.quickdish.api.promotion.PromotionEvaluation.CodeOutcome;
import ph.quickdish.api.promotion.PromotionEvaluation.ComponentAdjustment;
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

    private final PromotionQueryService promotions;
    private final PromotionEngine engine;
    private final PromotionReservationService reservations;
    private final OrderPromotionApplicationRepository applications;
    private final OrderPromotionAdjustmentRepository adjustments;

    PromotionApplicationService(PromotionQueryService promotions, PromotionEngine engine,
            PromotionReservationService reservations, OrderPromotionApplicationRepository applications,
            OrderPromotionAdjustmentRepository adjustments) {
        this.promotions = promotions;
        this.engine = engine;
        this.reservations = reservations;
        this.applications = applications;
        this.adjustments = adjustments;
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
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tableId, "tableId");
        Objects.requireNonNull(priced, "priced");
        Objects.requireNonNull(now, "now");
        PromotionContext context = new PromotionContext(tenant, now, PromotionContext.Channel.DINE_IN_QR, tableId,
                priced.lines(), promoCode);
        PromotionEvaluation evaluation = engine.evaluate(context, promotions.liveDefinitions(tenant, now));
        return new OrderPromotions(PromotionPolicy.VERSION, evaluation.grossCentavos(),
                evaluation.merchantDiscountCentavos(), evaluation.postPromotionSubtotalCentavos(),
                lineDiscounts(priced, evaluation), evaluation.appliedPromotions(),
                evaluation.componentAdjustments(), evaluation.codeOutcome(),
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

    /** The merchant promotions one order carries, as it was sold, in the order they were applied. */
    @Transactional(readOnly = true)
    public List<OrderPromotionView> findForOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return applications.findByRestaurantIdAndOrderIdOrderByPositionAsc(tenant.value(), orderId).stream()
                .map(application -> new OrderPromotionView(application.getName(), application.getPromotionType(),
                        application.getActivationMode(), application.getDiscountCentavos()))
                .toList();
    }

    private static List<Long> lineDiscounts(PricedOrder priced, PromotionEvaluation evaluation) {
        List<Long> discounts = new ArrayList<>(priced.lines().size());
        for (PricedLine ignored : priced.lines()) {
            discounts.add(0L);
        }
        for (ComponentAdjustment adjustment : evaluation.componentAdjustments()) {
            int position = adjustment.linePosition();
            discounts.set(position, discounts.get(position) + adjustment.discountCentavos());
        }
        return discounts;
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
            List<AppliedPromotion> promotions,
            List<ComponentAdjustment> adjustments,
            CodeOutcome codeOutcome,
            String appliedCode) {

        public OrderPromotions {
            Objects.requireNonNull(policyVersion, "policyVersion");
            Objects.requireNonNull(codeOutcome, "codeOutcome");
            lineDiscountCentavos = List.copyOf(lineDiscountCentavos);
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
    }

    /** One applied merchant promotion as a stored order carries it; it names no campaign identifier. */
    public record OrderPromotionView(String name, PromotionType type, ActivationMode activationMode,
            long discountCentavos) {
    }
}
