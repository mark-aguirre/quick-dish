package ph.quickdish.api.ordering;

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
import ph.quickdish.api.ordering.StaffOrderViews.OrderDetail;
import ph.quickdish.api.ordering.StaffOrderViews.OrderPage;
import ph.quickdish.api.ordering.StaffOrderViews.OrderSummary;

/**
 * Staff reads of the restaurant's orders for {@code ADMIN} and {@code KITCHEN} staff. The restaurant is the one bound
 * in {@link TenantContext} (from the verified access token) and is a predicate of every query; an order of another
 * restaurant is a {@code 404} identical to an unknown id. Lists are paged with a bounded page size, filtered only by
 * the allowlisted {@code status} and order-date range, and always sorted newest first with the id as tie-breaker, so a
 * page never repeats or skips a row while nothing changes.
 *
 * <p>The SQL text is fixed: filter values are only ever bound as parameters, never concatenated.
 */
@Service
@PreAuthorize("hasAnyRole('ADMIN', 'KITCHEN')")
public class StaffOrderService {

    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 100;

    private static final String CURRENCY = "PHP";
    private static final String SUMMARY_COLUMNS = """
            select o.id, o.order_number, o.table_label, o.chair_label, o.status, o.version, o.total_centavos, o.created_at,
                   o.updated_at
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

    StaffOrderService(JdbcClient jdbc, OrderRepository orders, OrderItemRepository items,
            OrderItemModifierRepository modifiers, OrderStatusEventRepository timeline) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.items = items;
        this.modifiers = modifiers;
        this.timeline = timeline;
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
        List<OrderSummary> rows = jdbc.sql(SUMMARY_COLUMNS + FILTERS
                        + " order by o.created_at desc, o.id desc limit :limit offset :offset")
                .param("restaurantId", tenant.value()).param("status", statusName)
                .param("from", from).param("to", to)
                .param("search", search).param("searchPattern", searchPattern)
                .param("limit", size).param("offset", (long) page * size)
                .query((rs, n) -> new OrderSummary(rs.getObject("id", UUID.class), rs.getString("order_number"),
                        rs.getString("table_label"), rs.getString("chair_label"),
                        OrderStatus.valueOf(rs.getString("status")),
                        rs.getLong("version"), rs.getLong("total_centavos"), CURRENCY,
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("updated_at", OffsetDateTime.class).toInstant()))
                .list();
        return new OrderPage(rows, page, size, total, (int) ((total + size - 1) / size));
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
        List<PublicOrderView.Item> lines = items.findByRestaurantIdAndOrderIdOrderByPositionAsc(tenant.value(), orderId)
                .stream()
                .map(item -> new PublicOrderView.Item(item.getProductName(), item.getQuantity(),
                        item.getUnitPriceCentavos(), item.getNote(), item.getLineTotalCentavos(),
                        item.getMerchantDiscountCentavos(), item.getNetLineTotalCentavos(),
                        item.getRewardPromotionName(), item.getBundlePromotionName(),
                        List.copyOf(chosen.getOrDefault(item.getId(), List.of()))))
                .toList();
        List<PublicOrderView.TimelineEntry> entries = timeline
                .findByRestaurantIdAndOrderIdOrderBySequenceAsc(tenant.value(), orderId).stream()
                .map(event -> new PublicOrderView.TimelineEntry(event.getStatus(), event.getOccurredAt()))
                .toList();
        return new OrderDetail(order.getId(), order.getOrderNumber(), order.getTableLabel(), order.getChairLabel(),
                order.getStatus(),
                order.getVersion(), order.getTotalCentavos(), CURRENCY, order.getCreatedAt(), order.getUpdatedAt(),
                lines, entries);
    }
}
