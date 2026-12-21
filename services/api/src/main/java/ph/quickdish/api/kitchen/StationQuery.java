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
 * scoped by restaurant id. Both join {@code deleted_at is null}: a category or product left pointing at a removed
 * station therefore reads as no station at all, which is the general kitchen ticket, rather than printing the name
 * of something the restaurant has taken away.
 */
@Service
public class StationQuery {

    private final JdbcClient jdbc;

    StationQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Where one product's line is prepared and acknowledged: the triple an order line snapshots at checkout and
     * then keeps for good.
     *
     * @param destination where the work is acknowledged
     * @param stationId the station as resolved, or null for the general kitchen ticket
     * @param stationName that station's name as it stands now, or null for the general kitchen ticket
     */
    public record Routing(StationDestination destination, UUID stationId, String stationName) {

        /** The general kitchen ticket: what a product with no override and no live station of its own resolves to. */
        public static final Routing KITCHEN_TICKET = new Routing(StationDestination.KITCHEN_BOARD, null, null);

        public Routing {
            Objects.requireNonNull(destination, "destination");
        }
    }

    /**
     * Where each of these products is prepared, in one statement, so a checkout of fifty lines does not become
     * fifty queries. Precedence is the product's own override first and its category second, and a product id
     * missing from the result reads as {@link Routing#KITCHEN_TICKET}.
     *
     * <p>Each column is selected through a {@code case} on {@code station_override} rather than a
     * {@code coalesce} of the two station ids: "override on, station null" means the general kitchen ticket and a
     * {@code coalesce} would collapse it into "inherit the category", which is the one case the two columns exist
     * to tell apart. Both station joins require {@code deleted_at is null}, so a line pointing at a removed
     * station resolves to the general kitchen ticket rather than naming something the restaurant has taken away.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, Routing> routingForProducts(TenantId tenant, Collection<UUID> productIds) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(productIds, "productIds");
        if (productIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Routing> routing = new HashMap<>();
        jdbc.sql("""
                select p.id as product_id,
                       case when p.station_override then own.destination else inherited.destination end
                           as destination,
                       case when p.station_override then own.id else inherited.id end as station_id,
                       case when p.station_override then own.name else inherited.name end as station_name
                  from products p
                  join categories c on c.restaurant_id = p.restaurant_id and c.id = p.category_id
                  left join kitchen_stations own on own.restaurant_id = p.restaurant_id and own.id = p.station_id
                   and own.deleted_at is null
                  left join kitchen_stations inherited on inherited.restaurant_id = c.restaurant_id
                   and inherited.id = c.station_id and inherited.deleted_at is null
                 where p.restaurant_id = :tenant and p.id in (:productIds)
                """)
                .param("tenant", tenant.value())
                .param("productIds", List.copyOf(productIds))
                .query((rs, row) -> {
                    String destination = rs.getString("destination");
                    return Map.entry(rs.getObject("product_id", UUID.class),
                            destination == null ? Routing.KITCHEN_TICKET
                                    : new Routing(StationDestination.valueOf(destination),
                                            rs.getObject("station_id", UUID.class), rs.getString("station_name")));
                })
                .list()
                .forEach(entry -> routing.put(entry.getKey(), entry.getValue()));
        return Map.copyOf(routing);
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
