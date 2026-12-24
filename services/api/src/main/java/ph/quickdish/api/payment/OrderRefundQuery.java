package ph.quickdish.api.payment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.payment.OrderRefundViews.Line;
import ph.quickdish.api.payment.OrderRefundViews.PublicRefund;
import ph.quickdish.api.payment.OrderRefundViews.Totals;

/**
 * What the order payloads read of one order's refunds. It is the read side of this feature: the order views need
 * the refunds and the totals where they already load the order, and the diner's page needs the two numbers that
 * are the diner's own money.
 *
 * <p>It carries no role of its own, because the roles are decided where the payloads are assembled: an
 * administrator receives the refunds and the totals, a kitchen caller receives none of them, and a diner receives
 * only what is theirs. The provider's refund identifier is masked here, inside this feature.
 *
 * <p>Every method runs inside the caller's transaction, which {@link Propagation#MANDATORY} enforces, and every
 * statement is scoped by restaurant id.
 */
@Service
public class OrderRefundQuery {

    /** The per-order refund cap, which is also what bounds the list a payload may carry. */
    static final int MAX_REFUNDS_PER_ORDER = 10;

    private static final String CURRENCY = "PHP";

    private final JdbcClient jdbc;

    OrderRefundQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * This order's refunds, newest first. The note comes from the act that created the refund, the requester's
     * name from the staff directory, and each line's name from the order line as it was sold.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<OrderRefundViews.Refund> refundsForOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        List<Row> rows = jdbc.sql("""
                select r.id, r.order_id, r.payment_id, r.kind, r.status, r.reason_code, r.amount_centavos,
                       r.gross_centavos, r.merchant_discount_centavos, r.vat_exempt_centavos,
                       r.statutory_discount_centavos, r.service_charge_centavos,
                       r.currency, r.provider_refund_id, r.provider_transfer_link,
                       r.failure_code, r.actor_id, u.display_name as actor_name, a.note, r.requested_at,
                       r.settled_at, r.created_at, r.updated_at
                  from order_refunds r
                  left join staff_users u on u.restaurant_id = r.restaurant_id and u.id = r.actor_id
                  left join order_staff_actions a on a.restaurant_id = r.restaurant_id and a.refund_id = r.id
                 where r.restaurant_id = :tenant and r.order_id = :orderId
                 order by r.created_at desc, r.id desc
                 limit :limit
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .param("limit", MAX_REFUNDS_PER_ORDER)
                .query(OrderRefundQuery::row)
                .list();
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<Line>> lines = linesByRefund(tenant, orderId);
        return rows.stream()
                .map(row -> new OrderRefundViews.Refund(row.id(), row.orderId(), row.paymentId(), row.mode(),
                        row.status(), row.reasonCode(), row.note(), row.amountCentavos(), row.grossCentavos(),
                        row.merchantDiscountCentavos(), row.vatExemptCentavos(), row.statutoryDiscountCentavos(),
                row.serviceChargeCentavos(),
                        row.currency(), List.copyOf(lines.getOrDefault(row.id(), List.of())),
                        ProviderIds.mask(row.providerRefundId()), row.claimLink(), row.failureCode(),
                        row.actorId(), row.actorName(), row.requestedAt(), row.settledAt(), row.createdAt(),
                        row.updatedAt()))
                .toList();
    }

    /**
     * One share's refunds, newest first. It is the same read with the share as the subject: a share has its own
     * payment, so its refunds are ordinary rows of the same table, and the act behind one is in the tab's trail
     * rather than the order's.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<OrderRefundViews.Refund> refundsForShare(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        List<Row> rows = jdbc.sql("""
                select r.id, r.order_id, r.payment_id, r.kind, r.status, r.reason_code, r.amount_centavos,
                       r.gross_centavos, r.merchant_discount_centavos, r.vat_exempt_centavos,
                       r.statutory_discount_centavos, r.service_charge_centavos,
                       r.currency, r.provider_refund_id, r.provider_transfer_link,
                       r.failure_code, r.actor_id, u.display_name as actor_name, a.note, r.requested_at,
                       r.settled_at, r.created_at, r.updated_at
                  from order_refunds r
                  left join staff_users u on u.restaurant_id = r.restaurant_id and u.id = r.actor_id
                  left join tab_staff_actions a on a.restaurant_id = r.restaurant_id and a.refund_id = r.id
                 where r.restaurant_id = :tenant and r.tab_share_id = :shareId
                 order by r.created_at desc, r.id desc
                 limit :limit
                """)
                .param("tenant", tenant.value())
                .param("shareId", shareId)
                .param("limit", MAX_REFUNDS_PER_ORDER)
                .query(OrderRefundQuery::row)
                .list();
        return rows.stream()
                .map(row -> new OrderRefundViews.Refund(row.id(), row.orderId(), row.paymentId(), row.mode(),
                        row.status(), row.reasonCode(), row.note(), row.amountCentavos(), row.grossCentavos(),
                        row.merchantDiscountCentavos(), row.vatExemptCentavos(), row.statutoryDiscountCentavos(),
                        row.serviceChargeCentavos(), row.currency(), List.of(),
                        ProviderIds.mask(row.providerRefundId()), row.claimLink(), row.failureCode(),
                        row.actorId(), row.actorName(), row.requestedAt(), row.settledAt(), row.createdAt(),
                        row.updatedAt()))
                .toList();
    }

    /**
     * One share's refund money, derived from the amounts and counters of every tender against it. A share of a
     * split bill may itself be settled by several tenders, so this sums them for the same reason an order's does.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Totals totalsForShare(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        return fold(jdbc.sql("""
                select p.amount_centavos, p.refunded_centavos, p.refund_pending_centavos, p.status,
                       p.provider, p.provider_payment_id, p.reconciliation_code
                  from payments p
                 where p.restaurant_id = :tenant and p.tab_share_id = :shareId
                """)
                .param("tenant", tenant.value())
                .param("shareId", shareId)
                .query((rs, row) -> tender(rs))
                .list());
    }

    /**
     * One order's refund money, derived from the amounts and counters of every tender against it so it can never
     * disagree with them. An order with no payment row has nothing to refund.
     *
     * <p>A bill may be settled by several tenders, so this sums them rather than expecting one. It used to read a
     * single row, which threw {@code IncorrectResultSizeDataAccessException} the moment a second tender existed —
     * on this path, that meant the receipt of a bill paid part in cash and part online could not be rendered at
     * all. An undivided sale has one row and sums to exactly what it read before.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Totals totalsForOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return fold(jdbc.sql("""
                select p.amount_centavos, p.refunded_centavos, p.refund_pending_centavos, p.status,
                       p.provider, p.provider_payment_id, p.reconciliation_code
                  from payments p
                 where p.restaurant_id = :tenant and p.order_id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> tender(rs))
                .list());
    }

    /** One tender of a bill, as the fold below reads it. */
    private record Tender(long amountCentavos, long refundedCentavos, long pendingCentavos,
            long refundableCentavos, boolean paid, RefundsUnavailableReason unavailable) {
    }

    private static Tender tender(ResultSet rs) throws SQLException {
        long amount = rs.getLong("amount_centavos");
        long refunded = rs.getLong("refunded_centavos");
        long pending = rs.getLong("refund_pending_centavos");
        return new Tender(amount, refunded, pending, refundable(rs, amount, refunded, pending),
                PaymentStatus.PAID.name().equals(rs.getString("status")), unavailable(rs));
    }

    /**
     * Every tender of one bill added up. What can come back is what arrived, so the state is measured against the
     * settled tenders; a bill whose only tender has not settled keeps being measured against that tender, which
     * is what an unpaid order has always reported. A reason not to refund at all belongs to the bill as soon as
     * one of its tenders carries it, because that tender's money is the money nobody can send back.
     */
    private static Totals fold(List<Tender> tenders) {
        if (tenders.isEmpty()) {
            return Totals.none();
        }
        long settled = tenders.stream().filter(Tender::paid).mapToLong(Tender::amountCentavos).sum();
        long amount = settled > 0 ? settled : tenders.stream().mapToLong(Tender::amountCentavos).sum();
        long refunded = tenders.stream().mapToLong(Tender::refundedCentavos).sum();
        long pending = tenders.stream().mapToLong(Tender::pendingCentavos).sum();
        long refundable = tenders.stream().mapToLong(Tender::refundableCentavos).sum();
        RefundsUnavailableReason unavailable = tenders.stream()
                .map(Tender::unavailable)
                .filter(Objects::nonNull)
                .min(Comparator.comparing(Enum::ordinal))
                .orElse(null);
        return new Totals(RefundState.of(amount, refunded, pending), refunded, refundable, pending, unavailable);
    }

    /**
     * How this order was paid, or null for an order with no payment row. The console reads it to know which act a
     * refund of this order is, and so which approval to ask a manager for: cash out of the drawer is
     * {@code PAYMENT_CASH_VOID} and a provider reversal is {@code ORDER_REFUND}. It names the rail and never the
     * provider's own method, so no provider detail reaches an order payload.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public OrderPaymentMethod paymentMethodForOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        // Every rail this bill was settled on, because a bill may have been settled on more than one. It reads
        // CASH only when the drawer is the only place money came from; a bill with any provider tender reads
        // PROVIDER, so the console asks for the stronger approval rather than the weaker one. Which approval a
        // particular reversal needs is decided at refund time from the tender it names, which is why a split bill
        // makes the console ask the cashier which one to send back.
        List<String> providers = jdbc.sql("""
                select distinct p.provider
                  from payments p
                 where p.restaurant_id = :tenant and p.order_id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query(String.class)
                .list();
        if (providers.isEmpty()) {
            return null;
        }
        return providers.stream().allMatch(RefundService.CASH_PROVIDER::equals) ? OrderPaymentMethod.CASH
                : OrderPaymentMethod.PROVIDER;
    }

    /**
     * The same money for a page of orders, in one statement, so a list of fifty does not become fifty queries.
     * An order with no payment row is simply absent from the answer.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, Totals> totalsForOrders(TenantId tenant, Collection<UUID> orderIds) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderIds, "orderIds");
        if (orderIds.isEmpty()) {
            return Map.of();
        }
        // Grouped by order and then folded, not put row by row: a bill settled by two tenders is two rows here,
        // and writing each one into the map left the list showing the last tender's figures as though they were
        // the whole bill's. An undivided sale is one row and folds to exactly what it read before.
        Map<UUID, List<Tender>> byOrder = new HashMap<>();
        jdbc.sql("""
                select p.order_id, p.amount_centavos, p.refunded_centavos, p.refund_pending_centavos, p.status,
                       p.provider, p.provider_payment_id, p.reconciliation_code
                  from payments p
                 where p.restaurant_id = :tenant and p.order_id in (:orderIds)
                """)
                .param("tenant", tenant.value())
                .param("orderIds", List.copyOf(orderIds))
                .query((rs, row) -> Map.entry(rs.getObject("order_id", UUID.class), tender(rs)))
                .list()
                .forEach(entry -> byOrder.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                        .add(entry.getValue()));
        Map<UUID, Totals> totals = new HashMap<>();
        byOrder.forEach((orderId, tenders) -> totals.put(orderId, fold(tenders)));
        return Map.copyOf(totals);
    }

    /**
     * What this order's holder is getting back. The claim link is the one a refund still on its way carries, which
     * is the only one worth showing: a settled refund's link has already been used or has expired.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PublicRefund publicRefund(TenantId tenant, UUID orderId) {
        Totals totals = totalsForOrder(tenant, orderId);
        String claimLink = jdbc.sql("""
                select provider_transfer_link
                  from order_refunds
                 where restaurant_id = :tenant and order_id = :orderId
                   and status in ('REQUESTED', 'PENDING') and provider_transfer_link is not null
                 order by created_at desc, id desc
                 limit 1
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query(String.class)
                .optional()
                .orElse(null);
        return new PublicRefund(totals.refundState(), totals.refundedCentavos(), totals.refundPendingCentavos(),
                claimLink);
    }

    private Map<UUID, List<Line>> linesByRefund(TenantId tenant, UUID orderId) {
        Map<UUID, List<Line>> lines = new HashMap<>();
        jdbc.sql("""
                select rl.refund_id, rl.order_item_id, oi.product_name, rl.quantity, rl.gross_centavos,
                       rl.amount_centavos
                  from order_refund_lines rl
                  join order_items oi on oi.restaurant_id = rl.restaurant_id and oi.order_id = rl.order_id
                   and oi.id = rl.order_item_id
                 where rl.restaurant_id = :tenant and rl.order_id = :orderId
                 order by oi.position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> Map.entry(rs.getObject("refund_id", UUID.class),
                        new Line(rs.getObject("order_item_id", UUID.class), rs.getString("product_name"),
                                rs.getInt("quantity"), rs.getLong("gross_centavos"),
                                rs.getLong("amount_centavos"))))
                .list()
                .forEach(entry -> lines.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                        .add(entry.getValue()));
        return lines;
    }

    /**
     * What is still refundable, which is nothing at all until the payment is {@code PAID}. An unpaid payment's
     * amount is what the diner <em>would</em> owe, not money the restaurant holds, so reporting it as refundable
     * would offer a staff member a refund of money nobody paid and would make the replay of an unpaid cancel say
     * an amount is owed.
     */
    private static long refundable(ResultSet rs, long amount, long refunded, long pending) throws SQLException {
        return PaymentStatus.PAID.name().equals(rs.getString("status")) ? amount - refunded - pending : 0;
    }

    /**
     * Why this payment cannot be refunded through the product at all, or null in every ordinary case.
     *
     * <p>Cash is the ordinary case with no provider identity: a counter payment never reaches a provider, so it
     * carries no {@code provider_payment_id} by design and the database forbids it one. Reading that absence as
     * "the provider sent no reference" told every console that every cash sale was unrefundable, and disabled the
     * one button a cashier needs to hand money back.
     */
    private static RefundsUnavailableReason unavailable(ResultSet rs) throws SQLException {
        if (RefundService.EXTERNAL_REFUND.equals(rs.getString("reconciliation_code"))) {
            return RefundsUnavailableReason.EXTERNAL_REFUND;
        }
        if (RefundService.CASH_PROVIDER.equals(rs.getString("provider"))) {
            return null;
        }
        if (PaymentStatus.PAID.name().equals(rs.getString("status")) && rs.getString("provider_payment_id") == null) {
            return RefundsUnavailableReason.NO_PROVIDER_PAYMENT_ID;
        }
        return null;
    }

    private static Row row(ResultSet rs, int number) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                rs.getObject("payment_id", UUID.class), RefundMode.valueOf(rs.getString("kind")),
                RefundStatus.valueOf(rs.getString("status")),
                OrderActionReason.valueOf(rs.getString("reason_code")), rs.getString("note"),
                rs.getLong("amount_centavos"), rs.getLong("gross_centavos"),
                rs.getLong("merchant_discount_centavos"), rs.getLong("vat_exempt_centavos"),
                rs.getLong("statutory_discount_centavos"), rs.getLong("service_charge_centavos"),
                currency(rs), rs.getString("provider_refund_id"),
                rs.getString("provider_transfer_link"), rs.getString("failure_code"),
                rs.getObject("actor_id", UUID.class), rs.getString("actor_name"), instant(rs, "requested_at"),
                instant(rs, "settled_at"), instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private static String currency(ResultSet rs) throws SQLException {
        String stored = rs.getString("currency");
        return stored == null ? CURRENCY : stored;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record Row(UUID id, UUID orderId, UUID paymentId, RefundMode mode, RefundStatus status,
            OrderActionReason reasonCode, String note, long amountCentavos, long grossCentavos,
            long merchantDiscountCentavos, long vatExemptCentavos, long statutoryDiscountCentavos,
            long serviceChargeCentavos, String currency,
            String providerRefundId, String claimLink, String failureCode, UUID actorId, String actorName,
            Instant requestedAt, Instant settledAt, Instant createdAt, Instant updatedAt) {
    }
}
