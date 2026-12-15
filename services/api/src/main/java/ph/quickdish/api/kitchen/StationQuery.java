package ph.quickdish.api.kitchen;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The only thing another feature reads a station through, so "which station does this line go to" has exactly one
 * owner and one answer. {@code ordering} must not name {@code kitchen_stations} or {@code categories} in its own
 * SQL — {@code ModuleBoundaryTest} reads its source to prove it — and {@code catalog} must not reach this
 * feature's repository, so both go through this port, as {@code ordering} already reaches the refund tables
 * through {@code RefundLineQuery}.
 *
 * <p>Both methods run inside the caller's transaction, which {@link Propagation#MANDATORY} enforces, and both are
 * scoped by restaurant id. Both join {@code deleted_at is null}: a category left pointing at a removed station
 * therefore reads as no station at all, which is the default kitchen ticket, rather than printing the name of
 * something the restaurant has taken away.
 */
@Service
public class StationQuery {

    private final JdbcClient jdbc;

    StationQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The station a line is prepared at, by {@code order_items.id}, which is unique across the restaurant. */
    public record StationLine(UUID stationId, String stationName) {
    }

    /**
     * The station of every line of these orders that resolves to one, in a single statement, so a board of three
     * hundred tickets does not become three hundred queries. The joins are inner throughout, so a line whose
     * product's category names no live station is simply absent: the caller reads a missing key as the
     * restaurant's default station.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, StationLine> stationsForItems(TenantId tenant, Collection<UUID> orderIds) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderIds, "orderIds");
        if (orderIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, StationLine> lines = new HashMap<>();
        jdbc.sql("""
                select oi.id as order_item_id, s.id as station_id, s.name as station_name
                  from order_items oi
                  join products p on p.restaurant_id = oi.restaurant_id and p.id = oi.product_id
                  join categories c on c.restaurant_id = p.restaurant_id and c.id = p.category_id
                  join kitchen_stations s on s.restaurant_id = c.restaurant_id and s.id = c.station_id
                   and s.deleted_at is null
                 where oi.restaurant_id = :tenant and oi.order_id in (:orderIds)
                """)
                .param("tenant", tenant.value())
                .param("orderIds", List.copyOf(orderIds))
                .query((rs, row) -> Map.entry(rs.getObject("order_item_id", UUID.class),
                        new StationLine(rs.getObject("station_id", UUID.class), rs.getString("station_name"))))
                .list()
                .forEach(entry -> lines.put(entry.getKey(), entry.getValue()));
        return Map.copyOf(lines);
    }

    /**
     * The name of one live station of this restaurant, or empty when the id names none. The two questions
     * {@code catalog} has are deliberately one call: empty is the validation failure when a category write names
     * a station, and a present value is the name that category's read returns, so the form and the write can
     * never disagree about what the station is.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<String> liveStationName(TenantId tenant, UUID stationId) {
        Objects.requireNonNull(tenant, "tenant");
        if (stationId == null) {
            return Optional.empty();
        }
        return jdbc.sql("""
                select s.name from kitchen_stations s
                 where s.restaurant_id = :tenant and s.id = :stationId and s.deleted_at is null
                """)
                .param("tenant", tenant.value())
                .param("stationId", stationId)
                .query(String.class)
                .optional();
    }
}
