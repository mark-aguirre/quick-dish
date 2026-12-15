package ph.quickdish.api.receipt;

import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Hands out one restaurant's receipt numbers, counted per restaurant and never reused. One upsert both creates the
 * counter row and increments it, and Postgres holds that row's lock until the issuing transaction ends: concurrent
 * issues of one restaurant are therefore serialized, never share a number, and a transaction that rolls back gives
 * its number back, so the series is gap-free by construction rather than by convention. Different restaurants touch
 * different rows and never block each other.
 *
 * <p>It is the same mechanism the order numbers already use, which is why it needs no backfill row and no change to
 * provisioning.
 */
@Component
class ReceiptNumbers {

    private final JdbcClient jdbc;

    ReceiptNumbers(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The restaurant's next number. Must run inside the transaction that inserts the receipt. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long next(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        return jdbc.sql("insert into restaurant_receipt_counters (restaurant_id, last_number) "
                        + "values (:restaurantId, 1) "
                        + "on conflict (restaurant_id) "
                        + "do update set last_number = restaurant_receipt_counters.last_number + 1, "
                        + "updated_at = now() "
                        + "returning last_number")
                .param("restaurantId", tenant.value())
                .query(Long.class)
                .single();
    }
}
