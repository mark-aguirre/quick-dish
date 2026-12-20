package ph.quickdish.api.ordering;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.identity.StaffPermission;
import ph.quickdish.api.ordering.StaffOrderViews.Item;
import ph.quickdish.api.ordering.StaffOrderViews.LastAction;
import ph.quickdish.api.ordering.StaffOrderViews.OrderDetail;
import ph.quickdish.api.ordering.StaffOrderViews.OrderPage;
import ph.quickdish.api.ordering.StaffOrderViews.OrderSummary;
import ph.quickdish.api.payment.OrderRefundQuery;
import ph.quickdish.api.payment.OrderRefundViews;
import ph.quickdish.api.payment.OrderRefundViews.Totals;
import ph.quickdish.api.payment.RefundLineQuery;
import ph.quickdish.api.payment.RefundState;
import ph.quickdish.api.receipt.OrderReceiptQuery;

/**
 * Staff reads of the restaurant's orders for {@code ADMIN} and {@code KITCHEN} staff. The restaurant is the one bound
 * in {@link TenantContext} (from the verified access token) and is a predicate of every query; an order of another
 * restaurant is a {@code 404} identical to an unknown id. Lists are paged with a bounded page size, filtered only by
 * the allowlisted {@code status} and order-date range, and always sorted newest first with the id as tie-breaker, so a
 * page never repeats or skips a row while nothing changes.
 *
 * <p>Refund money is for a caller who holds {@code PAYMENT_READ}. A kitchen token can reach these operations, so
 * the omission is made here rather than trusted to the console: a kitchen caller receives no refund totals, no
 * refund list and no action
 * trail, while the cancelled and refundable quantities per line stay, because the kitchen has to know which units
 * not to make. The refunds arrive from the payment side with the provider's identifier already masked.
 *
 * <p>The SQL text is fixed: filter values are only ever bound as parameters, never concatenated.
 */
@Service
@PreAuthorize("hasAuthority('PERM_ORDER_READ')")
public class StaffOrderService {

    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 100;

    private static final String CURRENCY = "PHP";
    private static final String SUMMARY_COLUMNS = """
            select o.id, o.order_number, o.table_label, o.chair_label, o.channel, o.status, o.version,
                   o.total_centavos + o.service_charge_centavos as total_centavos, o.created_at,
                   o.updated_at,
                   (select max(e.occurred_at) from order_status_events e
                     where e.restaurant_id = o.restaurant_id and e.order_id = o.id
                       and e.status = 'CANCELLED') as cancelled_at
              from orders o
            """;
    /** Each optional filter is a fixed fragment; a value only ever reaches the database as a bound parameter. */
    private static final String FILTERS = """
             where o.restaurant_id = :restaurantId
               and (cast(:status as varchar) is null or o.status = cast(:status as varchar))
               and (cast(:from as date) is null or o.order_date >= cast(:from as date))
               and (cast(:to as date) is null or o.order_date <= cast(:to as date))
               and (cast(:search as varchar) is null
                    or lower(o.order_number) like cast(:searchPattern as varchar) escape '!'
                    or lower(o.table_label) like cast(:searchPattern as varchar) escape '!'
                    or lower(o.status) like cast(:searchPattern as varchar) escape '!'
                    or exists (
                        select 1
                          from order_items oi
                         where oi.restaurant_id = o.restaurant_id
                           and oi.order_id = o.id
                           and lower(oi.product_name) like cast(:searchPattern as varchar) escape '!'))
            """;

    private final JdbcClient jdbc;
    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderItemModifierRepository modifiers;
    private final OrderStatusEventRepository timeline;
    private final OrderStaffActionRepository actions;
    private final RefundLineQuery refundLines;
    private final OrderRefundQuery refunds;
    private final OrderReceiptQuery receipts;

    StaffOrderService(JdbcClient jdbc, OrderRepository orders, OrderItemRepository items,
            OrderItemModifierRepository modifiers, OrderStatusEventRepository timeline,
            OrderStaffActionRepository actions, RefundLineQuery refundLines, OrderRefundQuery refunds,
            OrderReceiptQuery receipts) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.items = items;
        this.modifiers = modifiers;
        this.timeline = timeline;
        this.actions = actions;
        this.refundLines = refundLines;
        this.refunds = refunds;
        this.receipts = receipts;
    }

    /**
     * @param query case-insensitive partial match against the order number, table, status, or sold-item name
     * @param status only orders in this status, or null for every status
     * @param from only orders placed on or after this restaurant-local (Asia/Manila) date, or null
     * @param to only orders placed on or before this date, or null
     * @param page zero-based page number
     * @param size rows per page, 1 to {@link #MAX_PAGE_SIZE}
     */
    @Transactional(readOnly = true)
    public OrderPage list(String query, OrderStatus status, LocalDate from, LocalDate to, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw OrderRules.invalid("page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw OrderRules.invalid("from must not be after to.");
        }
        TenantId tenant = TenantContext.requireTenantId();
        String statusName = status == null ? null : status.name();
        String search = normalize(query);
        String searchPattern = search == null ? null : like(search);
        long total = jdbc.sql("select count(*) from orders o" + FILTERS)
                .param("restaurantId", tenant.value()).param("status", statusName)
                .param("from", from).param("to", to)
                .param("search", search).param("searchPattern", searchPattern)
                .query(Long.class).single();
        List<Row> rows = jdbc.sql(SUMMARY_COLUMNS + FILTERS
                        + " order by o.created_at desc, o.id desc limit :limit offset :offset")
                .param("restaurantId", tenant.value()).param("status", statusName)
                .param("from", from).param("to", to)
                .param("search", search).param("searchPattern", searchPattern)
                .param("limit", size).param("offset", (long) page * size)
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("order_number"),
                        rs.getString("table_label"), rs.getString("chair_label"),
                        OrderChannel.valueOf(rs.getString("channel")),
                        OrderStatus.valueOf(rs.getString("status")),
                        rs.getLong("version"), rs.getLong("total_centavos"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("updated_at", OffsetDateTime.class).toInstant(),
                        instant(rs, "cancelled_at")))
                .list();
        Map<UUID, Totals> totals = maySeeMoney()
                ? refunds.totalsForOrders(tenant, rows.stream().map(Row::id).toList())
                : Map.of();
        List<OrderSummary> summaries = rows.stream()
                .map(row -> summary(row, totals.get(row.id())))
                .toList();
        return new OrderPage(summaries, page, size, total, (int) ((total + size - 1) / size));
    }

    private OrderSummary summary(Row row, Totals totals) {
        boolean seesMoney = maySeeMoney();
        return new OrderSummary(row.id(), row.orderNumber(), row.tableNumber(), row.chairNumber(), row.channel(),
                row.status(),
                row.version(), row.totalCentavos(), CURRENCY, row.createdAt(), row.updatedAt(), row.cancelledAt(),
                seesMoney ? state(totals) : null,
                seesMoney ? refunded(totals) : null);
    }

    private static String normalize(String query) {
        if (query == null || query.isBlank()) return null;
        return query.trim().toLowerCase(Locale.ROOT);
    }

    private static String like(String query) {
        return "%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    /** One order of the signed-in restaurant with its lines and timeline. */
    @Transactional(readOnly = true)
    public OrderDetail get(UUID orderId) {
        TenantId tenant = TenantContext.requireTenantId();
        Order order = orders.findByIdAndRestaurantId(orderId, tenant.value()).orElseThrow(OrderRules::orderNotFound);
        Map<UUID, List<PublicOrderView.Modifier>> chosen = new HashMap<>();
        modifiers.findByRestaurantIdAndOrderIdOrderByPositionAsc(tenant.value(), orderId)
                .forEach(modifier -> chosen.computeIfAbsent(modifier.getOrderItemId(), key -> new ArrayList<>())
                        .add(new PublicOrderView.Modifier(modifier.getGroupName(), modifier.getOptionName(),
                                modifier.getPriceDeltaCentavos())));
        // The voided units have exactly one source, the refund lines, which this feature reads only through the
        // money side's own port.
        Map<UUID, Integer> cancelled = refundLines.cancelledQuantities(tenant, orderId);
        Map<UUID, Integer> refundable = refundLines.refundableQuantities(tenant, orderId);
        List<Item> lines = items.findByRestaurantIdAndOrderIdOrderByPositionAsc(tenant.value(), orderId)
                .stream()
                .map(item -> new Item(item.getProductName(), item.getQuantity(),
                        item.getUnitPriceCentavos(), item.getNote(), item.getLineTotalCentavos(),
                        item.getMerchantDiscountCentavos(), item.getNetLineTotalCentavos(),
                        item.getRewardPromotionName(), item.getBundlePromotionName(),
                        List.copyOf(chosen.getOrDefault(item.getId(), List.of())),
                        cancelled.getOrDefault(item.getId(), 0), item.getId(),
                        refundable.getOrDefault(item.getId(), item.getQuantity())))
                .toList();
        List<PublicOrderView.TimelineEntry> entries = timeline
                .findByRestaurantIdAndOrderIdOrderBySequenceAsc(tenant.value(), orderId).stream()
                .map(event -> new PublicOrderView.TimelineEntry(event.getStatus(), event.getOccurredAt()))
                .toList();
        Instant cancelledAt = entries.stream()
                .filter(entry -> entry.status() == OrderStatus.CANCELLED)
                .map(PublicOrderView.TimelineEntry::at)
                .reduce((first, second) -> second)
                .orElse(null);
        boolean seesMoney = maySeeMoney();
        Totals totals = seesMoney ? refunds.totalsForOrder(tenant, orderId) : null;
        List<OrderRefundViews.Refund> history = seesMoney ? refunds.refundsForOrder(tenant, orderId) : List.of();
        return new OrderDetail(order.getId(), order.getOrderNumber(), order.getTableLabel(), order.getChairLabel(),
                order.getChannel(), order.getStatus(),
                order.getVersion(),
                Math.addExact(order.getTotalCentavos(), order.getServiceChargeCentavos()),
                order.getServiceChargeCentavos(), CURRENCY, order.getCreatedAt(), order.getUpdatedAt(),
                lines, entries, cancelledAt, receipts.receiptNumber(tenant, orderId), history,
                seesMoney ? state(totals) : null,
                seesMoney ? refunded(totals) : null,
                seesMoney ? totals.refundableCentavos() : null,
                seesMoney ? totals.refundPendingCentavos() : null,
                seesMoney ? totals.refundsUnavailable() : null,
                seesMoney ? lastAction(tenant, orderId) : null,
                seesMoney ? refunds.paymentMethodForOrder(tenant, orderId) : null);
    }

    /** The newest act on this order, with the staff member who did it named by display name. */
    private LastAction lastAction(TenantId tenant, UUID orderId) {
        return actions.findFirstByRestaurantIdAndOrderIdOrderByCreatedAtDescIdDesc(tenant.value(), orderId)
                .map(action -> new LastAction(action.getAction(), action.getReasonCode(), action.getNote(),
                        actorName(tenant, action.getActorId()), action.getCreatedAt()))
                .orElse(null);
    }

    private String actorName(TenantId tenant, UUID actorId) {
        return jdbc.sql("select display_name from staff_users where restaurant_id = :tenant and id = :id")
                .param("tenant", tenant.value())
                .param("id", actorId)
                .query(String.class)
                .optional()
                .orElse("");
    }

    /**
     * Whether this caller may see the money on an order. The contract states it as "omitted for a {@code KITCHEN}
     * caller", and the permission that says so is {@code PAYMENT_READ}: the owner, the shift lead and the counter
     * hold it, and the board does not.
     */
    private static boolean maySeeMoney() {
        return CurrentStaff.current().holds(StaffPermission.PAYMENT_READ);
    }

    /** An order whose payment the list query found no row for has nothing refunded, which is still an answer. */
    private static RefundState state(Totals totals) {
        return totals == null ? RefundState.NONE : totals.refundState();
    }

    private static Long refunded(Totals totals) {
        return totals == null ? 0L : totals.refundedCentavos();
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record Row(UUID id, String orderNumber, String tableNumber, String chairNumber, OrderChannel channel,
            OrderStatus status, long version, long totalCentavos, Instant createdAt, Instant updatedAt,
            Instant cancelledAt) {
    }
}
