package ph.quickdish.api.catalog;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Merchant-scoped aggregation of ordered product quantities for customer menu highlights. */
@Repository
class ProductPopularityRepository {
    private final JdbcClient jdbc;

    ProductPopularityRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<UUID> topProductIds(UUID restaurantId, Collection<UUID> eligibleProductIds, int limit) {
        if (eligibleProductIds.isEmpty() || limit < 1) {
            return List.of();
        }
        return jdbc.sql("""
                select oi.product_id
                from order_items oi
                join orders o on o.restaurant_id = oi.restaurant_id and o.id = oi.order_id
                where oi.restaurant_id = :restaurantId
                  and oi.product_id in (:eligibleProductIds)
                  and o.status in ('NEW', 'ACCEPTED', 'PREPARING', 'READY', 'COMPLETED')
                group by oi.product_id
                order by sum(oi.quantity) desc, max(o.created_at) desc, oi.product_id
                limit :limit
                """)
                .param("restaurantId", restaurantId)
                .param("eligibleProductIds", eligibleProductIds)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }
}
