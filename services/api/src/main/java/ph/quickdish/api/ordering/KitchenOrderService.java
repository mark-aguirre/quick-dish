package ph.quickdish.api.ordering;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.StationDestination;
import ph.quickdish.api.ordering.KitchenOrderView.Item;
import ph.quickdish.api.ordering.KitchenOrderView.Modifier;
import ph.quickdish.api.ordering.OrderTicketService.Ticket;
import ph.quickdish.api.payment.RefundLineQuery;

/**
 * What the kitchen reads and does with orders: the board of paid, unfinished orders and the two-action workflow
 * {@code NEW -> PREPARING -> COMPLETED}, which is worked one ticket at a time. An order carries one ticket per
 * destination its lines were routed to, each with its own state, and the order's own status is the aggregate of
 * them: it reaches {@code COMPLETED} only when every destination with lines has. Historical {@code ACCEPTED} and
 * {@code READY} orders can complete directly.
 * Both operations are for {@code ADMIN} and {@code KITCHEN} staff and
 * work only on the restaurant bound in {@link TenantContext}, which comes from the verified access token; no parameter
 * selects another restaurant, and every query names the restaurant.
 *
 * <p>A transition is optimistic: the caller sends the version it saw. A different version, a concurrent writer that
 * committed first, an order that is not paid, and any state other than the next one are all refused with a
 * {@code 409} and change nothing. An order of another restaurant is a {@code 404} identical to an unknown id. Each
 * success appends one timeline entry, raises the version once and publishes one {@link OrderStatusChangedEvent} that
 * listeners receive only after the transaction commits.
 */
@Service
@PreAuthorize("hasAuthority('PERM_KITCHEN_BOARD')")
public class KitchenOrderService {

    /** The most orders one board returns; a kitchen never has this many in progress, so the cap only bounds a bug. */
    static final int BOARD_LIMIT = 300;

    private static final Logger LOG = LoggerFactory.getLogger(KitchenOrderService.class);
    private static final String CURRENCY = "PHP";
    private static final List<String> BOARD_STATUSES = List.of(
            OrderStatus.NEW.name(), OrderStatus.ACCEPTED.name(), OrderStatus.PREPARING.name(),
            OrderStatus.READY.name());
    private static final List<String> PAID_STATUSES = List.of(
            OrderStatus.NEW.name(), OrderStatus.ACCEPTED.name(), OrderStatus.PREPARING.name(),
            OrderStatus.READY.name(), OrderStatus.COMPLETED.name());

    private static final String ORDER_COLUMNS = """
            select o.id, o.order_number, o.table_label, o.chair_label, o.tab_round_sequence, o.channel, o.status,
                   o.version, o.total_centavos,
                   (select min(e.occurred_at) from order_status_events e
                     where e.restaurant_id = o.restaurant_id and e.order_id = o.id and e.status = 'NEW') as released_at,
                   (select max(e.occurred_at) from order_status_events e
                     where e.restaurant_id = o.restaurant_id and e.order_id = o.id) as changed_at
              from orders o
            """;

    private final JdbcClient jdbc;
    private final OrderRepository orders;
    private final OrderStatusEventRepository timeline;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final QuickDishMetrics metrics;
    private final RefundLineQuery refundLines;
    private final OrderTicketService tickets;

    KitchenOrderService(JdbcClient jdbc, OrderRepository orders, OrderStatusEventRepository timeline,
            ApplicationEventPublisher events, Clock clock, QuickDishMetrics metrics,
            RefundLineQuery refundLines, OrderTicketService tickets) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.timeline = timeline;
        this.events = events;
        this.clock = clock;
        this.metrics = metrics;
        this.refundLines = refundLines;
        this.tickets = tickets;
    }

    /** The signed-in restaurant's board, longest-waiting order first. */
    @Transactional(readOnly = true)
    public KitchenBoardView board() {
        TenantId tenant = TenantContext.requireTenantId();
        List<Row> rows = jdbc.sql(ORDER_COLUMNS + """
                 where o.restaurant_id = :restaurantId and o.status in (:statuses)
                 order by released_at asc nulls last, o.order_number asc, o.id asc
                 limit :limit
                """)
                .param("restaurantId", tenant.value())
                .param("statuses", BOARD_STATUSES)
                .param("limit", BOARD_LIMIT + 1)
                .query(KitchenOrderService::row)
                .list();
        boolean truncated = rows.size() > BOARD_LIMIT;
        if (truncated) {
            LOG.warn("Kitchen board hit its limit of {} orders", BOARD_LIMIT);
            rows = rows.subList(0, BOARD_LIMIT);
        }
        return new KitchenBoardView(withItems(tenant, rows), truncated);
    }

    /**
     * Moves one of the order's tickets one step along the workflow and re-derives the order from all of them.
     *
     * <p>The ticket is the one {@code stationId} names, or, when the caller names none, the order's only ticket,
     * or its kitchen-board ticket when it has several. That is what keeps every single-destination restaurant and
     * every client written before tickets existed working unchanged. An order whose work is split across several
     * station boards and no kitchen board is {@code 409 ticket-required}: the caller has to say which board it
     * moved.
     *
     * <p>The order's own status is derived, never sent: {@code PREPARING} once any ticket has started and
     * {@code COMPLETED} only when every one of them has completed. Its version rises on every tap whether or not
     * the derived status moved, because another board must see that something changed, while the timeline gets an
     * entry only when the status really did. A second board starting its own ticket on an order already
     * {@code PREPARING} would otherwise repeat an entry the customer reads.
     *
     * @param orderId the order to move
     * @param expectedVersion the version the caller last saw
     * @param stationId which ticket to move, or null to let the order's own tickets decide
     * @param target the status to move the selected ticket to; it must be its next one
     * @return the order after the change
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such order or
     *         the order has no ticket at that station, {@code 409} when the version is stale, a concurrent change
     *         won, no ticket could be chosen, or {@code target} is not the next step
     */
    @Transactional
    public KitchenOrderView advance(UUID orderId, long expectedVersion, UUID stationId, OrderStatus target) {
        TenantId tenant = TenantContext.requireTenantId();
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(target, "target");
        Order order = orders.findByIdAndRestaurantId(orderId, tenant.value())
                .orElseThrow(() -> {
                    metrics.transitionRefused("missing");
                    return OrderRules.orderNotFound();
                });
        if (order.getVersion() != expectedVersion) {
            metrics.transitionRefused("conflict");
            throw OrderRules.orderChanged();
        }
        OrderStatus from = order.getStatus();
        Instant now = clock.instant();
        OrderStatus derived = moveTicket(tenant, order, stationId, target, now);
        // Every tap dirties the row, so the version always rises and a second board reloading sees a change; only
        // a derived status that really moved also moves the order's own status.
        order.amend(now);
        if (derived != from) {
            order.advanceTo(derived, now);
        }
        try {
            // The UPDATE carries "where version = ?": a writer that committed after our read makes it affect no row.
            // It runs before the timeline insert so that the loser fails here, not on the timeline's unique key.
            orders.saveAndFlush(order);
        } catch (OptimisticLockingFailureException e) {
            metrics.transitionRefused("conflict");
            throw OrderRules.orderChanged();
        }
        if (derived != from) {
            int next = timeline.findFirstByRestaurantIdAndOrderIdOrderBySequenceDesc(tenant.value(), orderId)
                    .map(last -> last.getSequence() + 1).orElse(1);
            timeline.saveAndFlush(new OrderStatusEvent(tenant, orderId, next, derived, now));
        }
        LOG.info("Kitchen ticket moved orderNumber={} ticketTo={} orderFrom={} orderTo={}",
                order.getOrderNumber(), target, from, derived);
        events.publishEvent(new OrderStatusChangedEvent(tenant, orderId, order.getOrderNumber(),
                order.getTableLabel(), derived, order.getVersion(), now));
        return find(tenant, orderId).orElseThrow(OrderRules::orderNotFound);
    }

    /**
     * Writes the selected ticket and answers with the status the order's live tickets then add up to.
     *
     * <p>An order with no ticket row at all is one released before routing existed and missed by the backfill. It
     * still moves as a single unit, exactly as it did then, so no board is stranded by a ticket nobody opened.
     */
    private OrderStatus moveTicket(TenantId tenant, Order order, UUID stationId, OrderStatus target, Instant now) {
        List<Ticket> open = tickets.ticketsOf(tenant, order.getId());
        if (open.isEmpty()) {
            if (stationId != null) {
                metrics.transitionRefused("missing");
                throw OrderRules.ticketNotFound();
            }
            OrderStatus from = order.getStatus();
            if (from.kitchenSuccessor().filter(target::equals).isEmpty()) {
                metrics.transitionRefused("invalid");
                throw OrderRules.illegalTransition(from, target);
            }
            return target;
        }
        Ticket selected = select(open, stationId);
        TicketStatus ticketTarget = requireTicketSuccessor(selected, target);
        tickets.advanceTicket(tenant, order.getId(), selected.id(), ticketTarget, now);
        return OrderTicketService.derive(open.stream()
                .map(ticket -> ticket.id().equals(selected.id())
                        ? new Ticket(ticket.id(), ticket.orderId(), ticket.stationId(), ticket.stationName(),
                                ticketTarget)
                        : ticket)
                .toList());
    }

    /** The one ticket this request moves, by the rule documented on {@link #advance}. */
    private Ticket select(List<Ticket> open, UUID stationId) {
        if (stationId != null) {
            return open.stream().filter(ticket -> stationId.equals(ticket.stationId())).findFirst()
                    .orElseThrow(() -> {
                        metrics.transitionRefused("missing");
                        return OrderRules.ticketNotFound();
                    });
        }
        if (open.size() == 1) {
            return open.get(0);
        }
        // Naming no station on an order with several tickets means its kitchen-board ticket. Only an order whose
        // work is split across station boards alone leaves nothing for that to mean.
        return open.stream().filter(Ticket::isKitchenBoard).findFirst()
                .orElseThrow(() -> {
                    metrics.transitionRefused("invalid");
                    return OrderRules.ticketRequired();
                });
    }

    /** The ticket state {@code target} asks for, refused unless it is the selected ticket's next one. */
    private TicketStatus requireTicketSuccessor(Ticket selected, OrderStatus target) {
        TicketStatus requested = switch (target) {
            case PREPARING -> TicketStatus.PREPARING;
            case COMPLETED -> TicketStatus.COMPLETED;
            default -> null;
        };
        if (requested == null || selected.status().successor().filter(requested::equals).isEmpty()) {
            metrics.transitionRefused("invalid");
            throw OrderRules.illegalTransition(OrderStatus.valueOf(selected.status().name()), target);
        }
        return requested;
    }

    /**
     * One paid order of the signed-in restaurant, in the same shape the board returns, for a kitchen ticket. It
     * answers for a {@code COMPLETED} order too, because a ticket is reprinted after the order has left the board.
     *
     * @param orderId the order to read
     * @return the order
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such paid
     *         order; an unknown id, another restaurant's order, an unpaid order and a cancelled one are identical
     */
    @Transactional(readOnly = true)
    public KitchenOrderView order(UUID orderId) {
        TenantId tenant = TenantContext.requireTenantId();
        Objects.requireNonNull(orderId, "orderId");
        return find(tenant, orderId).orElseThrow(OrderRules::orderNotFound);
    }

    private Optional<KitchenOrderView> find(TenantId tenant, UUID orderId) {
        List<Row> rows = jdbc.sql(ORDER_COLUMNS + """
                 where o.restaurant_id = :restaurantId and o.id = :id and o.status in (:statuses)
                """)
                .param("restaurantId", tenant.value())
                .param("id", orderId)
                .param("statuses", PAID_STATUSES)
                .query(KitchenOrderService::row)
                .list();
        return withItems(tenant, rows).stream().findFirst();
    }

    /**
     * Adds every order's lines, chosen options and live tickets with a fixed number of queries, however many
     * orders there are.
     */
    private List<KitchenOrderView> withItems(TenantId tenant, List<Row> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = rows.stream().map(Row::id).toList();
        Map<UUID, List<Modifier>> chosen = new HashMap<>();
        jdbc.sql("""
                select order_item_id, group_name, option_name from order_item_modifiers
                 where restaurant_id = :restaurantId and order_id in (:ids)
                 order by order_item_id, position
                """)
                .param("restaurantId", tenant.value())
                .param("ids", ids)
                .query((rs, n) -> Map.entry(rs.getObject("order_item_id", UUID.class),
                        new Modifier(rs.getString("group_name"), rs.getString("option_name"))))
                .list()
                .forEach(entry -> chosen.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                        .add(entry.getValue()));
        // One statement for the whole board: the units taken off every ticket, read through the money side's own
        // port, which is the single source of that number.
        Map<UUID, Integer> cancelled = refundLines.cancelledQuantities(tenant, ids);
        // And one statement for every live ticket of the board, so a client can tell which of its boards each
        // order still has work on. Cancelled tickets are left out, so the view and the derivation read one set.
        Map<UUID, List<Ticket>> ticketsByOrder = tickets.ticketsOf(tenant, ids);
        Map<UUID, List<Item>> lines = new HashMap<>();
        jdbc.sql("""
                select id, order_id, product_name, quantity, note, reward_promotion_name,
                       bundle_promotion_name, destination, station_id, station_name
                  from order_items
                 where restaurant_id = :restaurantId and order_id in (:ids)
                 order by order_id, position
                """)
                .param("restaurantId", tenant.value())
                .param("ids", ids)
                .query((rs, n) -> {
                    UUID itemId = rs.getObject("id", UUID.class);
                    return Map.entry(rs.getObject("order_id", UUID.class),
                            new Item(rs.getString("product_name"), rs.getInt("quantity"), rs.getString("note"),
                                    rs.getString("reward_promotion_name"), rs.getString("bundle_promotion_name"),
                                    List.copyOf(chosen.getOrDefault(itemId, List.of())),
                                    cancelled.getOrDefault(itemId, 0),
                                    StationDestination.valueOf(rs.getString("destination")),
                                    rs.getObject("station_id", UUID.class), rs.getString("station_name")));
                })
                .list()
                .forEach(entry -> lines.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                        .add(entry.getValue()));
        return rows.stream()
                .map(row -> new KitchenOrderView(row.id(), row.orderNumber(), row.tableNumber(), row.chairNumber(),
                        row.roundLabel(), row.channel(), row.status(),
                        row.version(), row.totalCentavos(), CURRENCY, row.releasedAt(), row.changedAt(),
                        List.copyOf(lines.getOrDefault(row.id(), List.of())),
                        ticketsByOrder.getOrDefault(row.id(), List.of()).stream()
                                .map(ticket -> new KitchenOrderView.Ticket(ticket.stationId(),
                                        ticket.stationName(), ticket.status()))
                                .toList()))
                .toList();
    }

    private static Row row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        int roundSequence = rs.getInt("tab_round_sequence");
        return new Row(rs.getObject("id", UUID.class), rs.getString("order_number"), rs.getString("table_label"),
                rs.getString("chair_label"), rs.wasNull() ? null : "Round " + roundSequence,
                OrderChannel.valueOf(rs.getString("channel")),
                OrderStatus.valueOf(rs.getString("status")), rs.getLong("version"), rs.getLong("total_centavos"),
                instant(rs, "released_at"), instant(rs, "changed_at"));
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record Row(UUID id, String orderNumber, String tableNumber, String chairNumber, String roundLabel,
            OrderChannel channel, OrderStatus status, long version,
            long totalCentavos, Instant releasedAt, Instant changedAt) {
    }
}
