package ph.quickdish.api.ordering;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * An order's work, split by the destinations its lines were routed to. One row of
 * {@code order_destination_tickets} is one destination's share of one order, with its own
 * {@code NEW -> PREPARING -> COMPLETED} state, and {@code orders.status} is the aggregate of those rows.
 *
 * <p>The table belongs to this feature because it is order lifecycle state, written in the same transaction as the
 * order's release and its transitions. It is mutable by design, which is why it is a table of its own and not more
 * columns on {@code order_items}, whose rows the database refuses to update at all. It carries no version column:
 * every ticket change bumps {@code orders.version} in the same transaction, so the optimistic lock the clients
 * already send keeps serialising concurrent taps.
 *
 * <p>Every method runs inside the caller's transaction, which {@link Propagation#MANDATORY} enforces, and every
 * statement names the restaurant.
 */
@Service
public class OrderTicketService {

    private static final Logger LOG = LoggerFactory.getLogger(OrderTicketService.class);

    private final JdbcClient jdbc;

    OrderTicketService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One destination's work on one order.
     *
     * @param id the ticket row, which the transition writes by
     * @param orderId the order it belongs to
     * @param stationId the station whose own board works it, or null for the order's kitchen-board ticket
     * @param stationName that station's name as it stood when the order was released, or null for the kitchen
     *        ticket; frozen, so a station renamed since still reads as the cook saw it
     * @param status how far this destination has got
     */
    public record Ticket(UUID id, UUID orderId, UUID stationId, String stationName, TicketStatus status) {

        /** Whether this is the order's single kitchen-board ticket rather than a station's own board. */
        public boolean isKitchenBoard() {
            return stationId == null;
        }
    }

    /**
     * Opens the tickets an order's lines call for, which is what releasing it to the kitchen means. Every line
     * routed to the kitchen board shares one ticket whatever station it names, because that destination is today's
     * behaviour and a station is only a grouping label on that board; each separate-board station with lines gets
     * its own; a line that needs no ticket gets nothing.
     *
     * <p>It is idempotent by construction: the insert conflicts against the unique index on
     * {@code (restaurant_id, order_id, station_id)} and does nothing, so a retried payment webhook or a repeated
     * cash release cannot open a board twice.
     *
     * @return how many tickets this call opened. Zero means the order has no work at all — every line needs no
     *         ticket — and the caller completes it instead of putting it on a board
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int openTickets(TenantId tenant, UUID orderId, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(now, "now");
        int opened = jdbc.sql("""
                insert into order_destination_tickets (
                        id, restaurant_id, order_id, station_id, station_name, status, created_at, updated_at)
                select gen_random_uuid(), :tenant, :orderId, d.station_id, d.station_name, 'NEW', :now, :now
                  from (select case when oi.destination = 'SEPARATE_BOARD' then oi.station_id end as station_id,
                               max(case when oi.destination = 'SEPARATE_BOARD' then oi.station_name end)
                                   as station_name
                          from order_items oi
                         where oi.restaurant_id = :tenant
                           and oi.order_id = :orderId
                           and oi.destination <> 'NO_TICKET'
                         group by case when oi.destination = 'SEPARATE_BOARD' then oi.station_id end) d
                    on conflict (restaurant_id, order_id, station_id) do nothing
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .param("now", utc(now))
                .update();
        if (opened == 0) {
            LOG.debug("No kitchen ticket was opened for an order orderId={}", orderId);
        }
        return opened;
    }

    /**
     * Cancels every open ticket of an order, which is what cancelling the order does to the work a cook had left.
     * A cancelled ticket is excluded from the derivation, so cancelling can never leave an order derivable back to
     * {@code PREPARING}. A ticket already completed keeps its completion: that food was made.
     *
     * @return how many tickets were closed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int cancelTickets(TenantId tenant, UUID orderId, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(now, "now");
        return jdbc.sql("""
                update order_destination_tickets
                   set status = 'CANCELLED', updated_at = :now
                 where restaurant_id = :tenant and order_id = :orderId and status in ('NEW', 'PREPARING')
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .param("now", utc(now))
                .update();
    }

    /**
     * The live tickets of these orders, by order id, in one statement so a board of three hundred orders does not
     * become three hundred queries. Cancelled tickets are left out, so the view and the derivation read the same
     * set. An order with no entry has no ticket row at all, which is an order released before routing existed.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, List<Ticket>> ticketsOf(TenantId tenant, Collection<UUID> orderIds) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderIds, "orderIds");
        if (orderIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<Ticket>> byOrder = new HashMap<>();
        jdbc.sql("""
                select id, order_id, station_id, station_name, status
                  from order_destination_tickets
                 where restaurant_id = :tenant and order_id in (:orderIds) and status <> 'CANCELLED'
                 order by order_id, station_name nulls first, station_id
                """)
                .param("tenant", tenant.value())
                .param("orderIds", List.copyOf(orderIds))
                .query((rs, row) -> new Ticket(rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class), rs.getObject("station_id", UUID.class),
                        rs.getString("station_name"), TicketStatus.valueOf(rs.getString("status"))))
                .list()
                .forEach(ticket -> byOrder.computeIfAbsent(ticket.orderId(), key -> new ArrayList<>()).add(ticket));
        return byOrder;
    }

    /** The live tickets of one order, in the same order a board reads them. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Ticket> ticketsOf(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(orderId, "orderId");
        return ticketsOf(tenant, List.of(orderId)).getOrDefault(orderId, List.of());
    }

    /**
     * Moves one ticket to its next state and stamps the time it got there. The caller has already established
     * that {@code target} is the ticket's successor and holds the order's optimistic lock, which is what
     * serialises two cooks tapping the same ticket.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void advanceTicket(TenantId tenant, UUID orderId, UUID ticketId, TicketStatus target, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(ticketId, "ticketId");
        Objects.requireNonNull(target, "target");
        int moved = jdbc.sql("""
                update order_destination_tickets
                   set status = :status,
                       started_at = case when :starting then :now else started_at end,
                       completed_at = case when :completing then :now else completed_at end,
                       updated_at = :now
                 where restaurant_id = :tenant and order_id = :orderId and id = :ticketId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .param("ticketId", ticketId)
                .param("status", target.name())
                // Decided here rather than by comparing the bound status inside the statement, so the parameter is
                // a boolean the database can type without an inference rule.
                .param("starting", target == TicketStatus.PREPARING)
                .param("completing", target == TicketStatus.COMPLETED)
                .param("now", utc(now))
                .update();
        if (moved != 1) {
            throw new IllegalStateException("The ticket read in this transaction could no longer be written");
        }
    }

    /**
     * The order status a set of live tickets adds up to: {@code COMPLETED} when every one of them has completed,
     * {@code PREPARING} once any has started, and {@code NEW} while none has. It is a pure function of the ticket
     * states, which is what lets the one transaction that writes a ticket also write the order's status without
     * either becoming a second source of the same fact.
     *
     * @param tickets the order's live tickets; never empty, because an order with none is not derived at all
     */
    public static OrderStatus derive(Collection<Ticket> tickets) {
        Objects.requireNonNull(tickets, "tickets");
        if (tickets.isEmpty()) {
            throw new IllegalArgumentException("An order with no ticket has no derived status");
        }
        if (tickets.stream().allMatch(ticket -> ticket.status() == TicketStatus.COMPLETED)) {
            return OrderStatus.COMPLETED;
        }
        if (tickets.stream().anyMatch(ticket -> ticket.status() != TicketStatus.NEW)) {
            return OrderStatus.PREPARING;
        }
        return OrderStatus.NEW;
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
