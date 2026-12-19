package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.DiscountPreference;
import ph.quickdish.api.discount.DiscountSelectionOption;
import ph.quickdish.api.discount.DiscountSelectionReason;
import ph.quickdish.api.discount.RecordedDiscountSelection;
import ph.quickdish.api.discount.ServiceCharge;
import ph.quickdish.api.ordering.PublicOrderView.Item;
import ph.quickdish.api.ordering.PublicOrderView.Modifier;
import ph.quickdish.api.ordering.PublicOrderView.Promotion;
import ph.quickdish.api.ordering.PublicOrderView.TimelineEntry;
import ph.quickdish.api.payment.OrderPaymentQuery;
import ph.quickdish.api.payment.OrderRefundQuery;
import ph.quickdish.api.payment.OrderRefundViews;
import ph.quickdish.api.payment.RefundLineQuery;
import ph.quickdish.api.promotion.PromotionApplicationService;

/**
 * Lets the holder of an order token read their order. The pair (public id, token) is the only way in: the order is
 * found only when the public id AND the SHA-256 of the token match the same row, and that row's own restaurant then
 * scopes every later read. Missing, malformed, wrong and another order's token are all the same empty result.
 */
@Service
public class PublicOrderService {

    private static final String CURRENCY = "PHP";

    private final JdbcClient jdbc;
    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderItemModifierRepository modifiers;
    private final OrderStatusEventRepository events;
    private final OrderStaffActionRepository actions;
    private final PromotionApplicationService promotions;
    private final RefundLineQuery refundLines;
    private final OrderRefundQuery refunds;
    private final OrderPaymentQuery paidPayments;

    PublicOrderService(JdbcClient jdbc, OrderRepository orders, OrderItemRepository items,
            OrderItemModifierRepository modifiers, OrderStatusEventRepository events,
            OrderStaffActionRepository actions, PromotionApplicationService promotions,
            RefundLineQuery refundLines, OrderRefundQuery refunds, OrderPaymentQuery paidPayments) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.items = items;
        this.modifiers = modifiers;
        this.events = events;
        this.actions = actions;
        this.promotions = promotions;
        this.refundLines = refundLines;
        this.refunds = refunds;
        this.paidPayments = paidPayments;
    }

    /**
     * @param publicId the order's public id from the URL; anything, including null
     * @param token the {@code X-Order-Token} value; anything, including null
     * @return the order when the token belongs to it, otherwise empty
     */
    @Transactional(readOnly = true)
    public Optional<PublicOrderView> find(String publicId, String token) {
        return authorize(publicId, token)
                .flatMap(order -> view(new Holder(order.orderId(), order.tenantId().value())));
    }

    /** Validates the public-id/token pair without exposing whether either value exists. */
    @Transactional(readOnly = true)
    public Optional<AuthorizedOrder> authorize(String publicId, String token) {
        if (!OrderTokens.isWellFormed(token)) {
            return Optional.empty();
        }
        Optional<UUID> id = parse(publicId);
        if (id.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("select id, restaurant_id from orders where public_id = :publicId "
                        + "and access_token_hash = :hash")
                .param("publicId", id.get())
                .param("hash", OrderTokens.hash(token))
                .query((rs, row) -> new AuthorizedOrder(rs.getObject("id", UUID.class),
                        new TenantId(rs.getObject("restaurant_id", UUID.class))))
                .optional();
    }

    private Optional<PublicOrderView> view(Holder holder) {
        return orders.findByIdAndRestaurantId(holder.orderId(), holder.restaurantId()).map(order -> {
            Map<UUID, List<Modifier>> chosen = new HashMap<>();
            modifiers.findByRestaurantIdAndOrderIdOrderByPositionAsc(holder.restaurantId(), holder.orderId())
                    .forEach(modifier -> chosen.computeIfAbsent(modifier.getOrderItemId(), key -> new ArrayList<>())
                            .add(new Modifier(modifier.getGroupName(), modifier.getOptionName(),
                                    modifier.getPriceDeltaCentavos())));
            TenantId tenant = new TenantId(holder.restaurantId());
            // The units taken off the ticket have exactly one source, the refund lines, which this feature reads
            // only through the money side's own port.
            Map<UUID, Integer> cancelled = refundLines.cancelledQuantities(tenant, holder.orderId());
            List<Item> lines = items
                    .findByRestaurantIdAndOrderIdOrderByPositionAsc(holder.restaurantId(), holder.orderId())
                    .stream()
                    .map(item -> new Item(item.getProductName(), item.getQuantity(), item.getUnitPriceCentavos(),
                            item.getNote(), item.getLineTotalCentavos(), item.getMerchantDiscountCentavos(),
                            item.getNetLineTotalCentavos(), item.getRewardPromotionName(),
                            item.getBundlePromotionName(),
                            List.copyOf(chosen.getOrDefault(item.getId(), List.of())),
                            cancelled.getOrDefault(item.getId(), 0)))
                    .toList();
            List<TimelineEntry> timeline = events
                    .findByRestaurantIdAndOrderIdOrderBySequenceAsc(holder.restaurantId(), holder.orderId())
                    .stream().map(event -> new TimelineEntry(event.getStatus(), event.getOccurredAt())).toList();
            List<Promotion> applied = promotions
                    .findForOrder(new TenantId(holder.restaurantId()), holder.orderId()).stream()
                    .map(promotion -> new Promotion(promotion.name(), promotion.type().name(),
                            promotion.activationMode().name(), promotion.discountCentavos(),
                            promotion.granted()))
                    .toList();
            PricingView pricing = pricing(holder, order.getServiceChargeRateBp());
            // Whether a receipt can be read is the payment's own answer, taken from the money side's port.
            boolean receiptAvailable = paidPayments.paidPayment(tenant, holder.orderId()).isPresent();
            // The headline total is what the diner owes, service charge included, which is the one number the
            // status page and the payment screen have to agree on. An order created before calculations were
            // snapshotted has none, which the contract allows for `calculation` alone: its total is the one
            // frozen on the order row, and it carries no service charge, because neither existed back then.
            long totalCentavos = pricing.calculation() == null ? order.getTotalCentavos()
                    : pricing.calculation().amountDueCentavos();
            long serviceChargeCentavos = pricing.calculation() == null ? 0
                    : pricing.calculation().serviceChargeCentavos();
            return new PublicOrderView(order.getPublicId(), order.getOrderNumber(), order.getStatus(),
                    totalCentavos, serviceChargeCentavos,
                    CURRENCY, new PublicOrderView.Restaurant(order.getRestaurantName()),
                    new PublicOrderView.Table(order.getTableLabel()),
                    order.getChairLabel() == null ? null : new PublicOrderView.Chair(order.getChairLabel()),
                    order.getCreatedAt(), lines, timeline, applied, pricing.claim(), pricing.calculation(),
                    refund(tenant, holder.orderId(), order.getStatus(), timeline), receiptAvailable);
        });
    }

    /**
     * What the diner is getting back, and why. The reason is one fixed sentence chosen from the reason code of the
     * act that cancelled the order: free staff text written for colleagues is never rendered to a stranger, and
     * neither is the actor or the code itself.
     */
    private PublicOrderView.Refund refund(TenantId tenant, UUID orderId, OrderStatus status,
            List<TimelineEntry> timeline) {
        OrderRefundViews.PublicRefund money = refunds.publicRefund(tenant, orderId);
        Instant cancelledAt = status != OrderStatus.CANCELLED ? null : timeline.stream()
                .filter(entry -> entry.status() == OrderStatus.CANCELLED)
                .map(TimelineEntry::at)
                .reduce((first, second) -> second)
                .orElse(null);
        String reason = status != OrderStatus.CANCELLED ? null
                : actions.findFirstByRestaurantIdAndOrderIdOrderByCreatedAtDescIdDesc(tenant.value(), orderId)
                        .map(action -> action.getReasonCode().dinerSentence())
                        .orElse(null);
        return new PublicOrderView.Refund(money.state(), money.refundedCentavos(), money.refundPendingCentavos(),
                CURRENCY, cancelledAt, reason, money.claimLink());
    }

    private PricingView pricing(Holder holder, int serviceChargeRateBasisPoints) {
        return jdbc.sql("""
                select cs.calculation_version, cs.gross_centavos, cs.merchant_discount_centavos,
                       cs.post_promotion_gross_centavos, cs.eligible_base_centavos,
                       cs.vat_exempt_centavos, cs.discount_centavos, cs.payable_centavos, cs.provisional,
                       sc.claim_type, sc.status as claim_status, sc.id_reference_masked, sc.rejection_reason,
                       d.selection_version, d.selected_option, d.selection_reason, d.customer_preference,
                       d.merchant_payable_centavos, d.statutory_payable_centavos,
                       d.merchant_discount_forgone_centavos, d.statutory_benefit_forgone_centavos,
                       d.excluded_reward_line_count, d.provisional as selection_provisional
                  from orders o
                  left join calculation_snapshots cs
                    on cs.restaurant_id = o.restaurant_id and cs.id = o.current_calculation_snapshot_id
                  left join statutory_claims sc
                    on sc.restaurant_id = cs.restaurant_id and sc.id = cs.claim_id
                  left join order_discount_selections d
                    on d.restaurant_id = cs.restaurant_id and d.snapshot_id = cs.id
                 where o.restaurant_id = :tenant and o.id = :orderId
                """)
                .param("tenant", holder.restaurantId())
                .param("orderId", holder.orderId())
                .query((row, number) -> {
                    String version = row.getString("calculation_version");
                    if (version == null) {
                        return new PricingView(null, null);
                    }
                    String claimType = row.getString("claim_type");
                    PublicOrderView.StatutoryClaim claim = claimType == null ? null
                            : new PublicOrderView.StatutoryClaim(claimType, row.getString("claim_status"),
                                    row.getString("id_reference_masked"), row.getString("rejection_reason"));
                    String selectionVersion = row.getString("selection_version");
                    String preference = row.getString("customer_preference");
                    RecordedDiscountSelection selection = selectionVersion == null ? null
                            : new RecordedDiscountSelection(selectionVersion,
                                    DiscountSelectionOption.valueOf(row.getString("selected_option")),
                                    DiscountSelectionReason.valueOf(row.getString("selection_reason")),
                                    row.getLong("merchant_payable_centavos"),
                                    row.getLong("statutory_payable_centavos"),
                                    row.getLong("merchant_discount_forgone_centavos"),
                                    row.getLong("statutory_benefit_forgone_centavos"),
                                    row.getInt("excluded_reward_line_count"),
                                    row.getBoolean("selection_provisional"),
                                    preference == null ? null : DiscountPreference.valueOf(preference));
                    long payable = row.getLong("payable_centavos");
                    // Recomputed from the order's own snapshotted rate and this snapshot's payable, which is the
                    // same pure function that wrote the order's stored amount, so the two cannot disagree.
                    long serviceCharge = ServiceCharge.on(payable, serviceChargeRateBasisPoints);
                    PublicOrderView.Calculation calculation = new PublicOrderView.Calculation(version,
                            row.getLong("gross_centavos"), row.getLong("merchant_discount_centavos"),
                            row.getLong("post_promotion_gross_centavos"), row.getLong("eligible_base_centavos"),
                            row.getLong("vat_exempt_centavos"), row.getLong("discount_centavos"),
                            payable, serviceChargeRateBasisPoints, serviceCharge,
                            Math.addExact(payable, serviceCharge), row.getBoolean("provisional"), selection);
                    return new PricingView(claim, calculation);
                })
                .single();
    }

    private static Optional<UUID> parse(String publicId) {
        try {
            return Optional.of(UUID.fromString(publicId));
        } catch (IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }

    private record PricingView(PublicOrderView.StatutoryClaim claim, PublicOrderView.Calculation calculation) {
    }

    /** Internal identity returned only after the public token is verified. */
    public record AuthorizedOrder(UUID orderId, TenantId tenantId) {
    }

    private record Holder(UUID orderId, UUID restaurantId) {
    }
}
