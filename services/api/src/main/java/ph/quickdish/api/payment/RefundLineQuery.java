package ph.quickdish.api.payment;

import java.util.Collection;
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

/**
 * The only thing the ordering side reads of this feature's refund tables, so the units a refund took off a ticket
 * have exactly one owner and each of the two numbers built from them has exactly one source.
 *
 * <p>The two answers are deliberately different questions. What the kitchen, the diner and the staff screen call
 * the cancelled quantity counts <em>every</em> refund's lines, failed ones included: the cook stopped making those
 * units the moment the ticket changed and a provider timeout does not put them back. What is still refundable
 * counts only refunds that are not failed, because a failed refund moved no money, so those units are owed again.
 * The two therefore differ by exactly the units of failed refunds, and a staff screen shows both.
 *
 * <p>Both methods run inside the caller's transaction, which {@link Propagation#MANDATORY} enforces, and both are
 * scoped by restaurant id. Every line of the order is in both answers, with zero where nothing was refunded.
 */
@Service
public class RefundLineQuery {

    private final JdbcClient jdbc;

    RefundLineQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Units of each line a refund has taken off the ticket, by {@code order_items.id}, counting failed refunds. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, Integer> cancelledQuantities(TenantId tenant, UUID orderId) {
        return quantities(tenant, orderId, """
                select oi.id as order_item_id,
                       coalesce(sum(rl.quantity), 0) as units
                  from order_items oi
                  left join order_refund_lines rl
                    on rl.restaurant_id = oi.restaurant_id and rl.order_id = oi.order_id
                   and rl.order_item_id = oi.id
                 where oi.restaurant_id = :tenant and oi.order_id = :orderId
                 group by oi.id
                """);
    }

    /** Units of each line still refundable: what was sold less the units of refunds that are not failed. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, Integer> refundableQuantities(TenantId tenant, UUID orderId) {
        return quantities(tenant, orderId, """
                select oi.id as order_item_id,
                       oi.quantity - coalesce(sum(rl.quantity) filter (where r.status <> 'FAILED'), 0) as units
                  from order_items oi
                  left join order_refund_lines rl
                    on rl.restaurant_id = oi.restaurant_id and rl.order_id = oi.order_id
                   and rl.order_item_id = oi.id
                  left join order_refunds r
                    on r.restaurant_id = rl.restaurant_id and r.id = rl.refund_id
                 where oi.restaurant_id = :tenant and oi.order_id = :orderId
                 group by oi.id, oi.quantity
                """);
    }

    /**
     * The same answer for a board's worth of orders, in one statement, so a board of three hundred tickets does
     * not become three hundred queries. The key is still the order line, which is unique across the restaurant.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, Integer> cancelledQuantities(TenantId tenant, Collection<UUID> orderIds) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderIds, "orderIds");
        if (orderIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Integer> units = new HashMap<>();
        jdbc.sql("""
                select oi.id as order_item_id,
                       coalesce(sum(rl.quantity), 0) as units
                  from order_items oi
                  left join order_refund_lines rl
                    on rl.restaurant_id = oi.restaurant_id and rl.order_id = oi.order_id
                   and rl.order_item_id = oi.id
                 where oi.restaurant_id = :tenant and oi.order_id in (:orderIds)
                 group by oi.id
                """)
                .param("tenant", tenant.value())
                .param("orderIds", List.copyOf(orderIds))
                .query((rs, row) -> Map.entry(rs.getObject("order_item_id", UUID.class), rs.getInt("units")))
                .list()
                .forEach(entry -> units.put(entry.getKey(), entry.getValue()));
        return Map.copyOf(units);
    }

    private Map<UUID, Integer> quantities(TenantId tenant, UUID orderId, String sql) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Map<UUID, Integer> units = new HashMap<>();
        jdbc.sql(sql)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> Map.entry(rs.getObject("order_item_id", UUID.class), rs.getInt("units")))
                .list()
                .forEach(entry -> units.put(entry.getKey(), entry.getValue()));
        return Map.copyOf(units);
    }
}
