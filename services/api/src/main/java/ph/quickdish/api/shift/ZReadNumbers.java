package ph.quickdish.api.shift;

import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Hands out one restaurant's Z numbers, counted per restaurant and never reused. One upsert both creates the
 * counter row and increments it, and Postgres holds that row's lock until the taking transaction ends: two
 * managers closing the same restaurant's day serialise, never share a number, and a transaction that rolls back
 * gives its number back, so the series is gap-free by construction rather than by convention.
 *
 * <p>It is a separate table from the receipt counter on purpose: sharing that row would make every sale's receipt
 * wait behind a day close.
 */
@Component
class ZReadNumbers {

    private final JdbcClient jdbc;

    ZReadNumbers(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The restaurant's next Z number. Must run inside the transaction that inserts the read. */
    @Transactional(propagation = Propagation.MANDATORY)
    long next(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        return jdbc.sql("""
                insert into restaurant_shift_counters (restaurant_id, last_z_number)
                values (:restaurantId, 1)
                on conflict (restaurant_id)
                do update set last_z_number = restaurant_shift_counters.last_z_number + 1, updated_at = now()
                returning last_z_number
                """)
                .param("restaurantId", tenant.value())
                .query(Long.class)
                .single();
    }
}
