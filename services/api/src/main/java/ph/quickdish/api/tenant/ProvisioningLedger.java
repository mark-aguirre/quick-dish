package ph.quickdish.api.tenant;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Operator-level idempotency ledger. A key is claimed with {@code insert ... on conflict do
 * nothing}: a concurrent claimer of the same key blocks until the first transaction commits or
 * rolls back, so exactly one request creates the tenant. Plain SQL is used because the ledger is not
 * tenant data (it exists before the tenant does).
 */
@Component
class ProvisioningLedger {

    record Entry(String fingerprint, UUID restaurantId) {
    }

    private final JdbcClient jdbc;

    ProvisioningLedger(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return true when this caller now owns the key; false when it was already claimed */
    boolean tryClaim(String idempotencyKey, String fingerprint) {
        return jdbc.sql("""
                insert into restaurant_provisioning_requests (idempotency_key, request_fingerprint)
                values (:key, :fingerprint)
                on conflict (idempotency_key) do nothing
                """)
                .param("key", idempotencyKey)
                .param("fingerprint", fingerprint)
                .update() == 1;
    }

    Optional<Entry> find(String idempotencyKey) {
        return jdbc.sql("""
                select request_fingerprint, restaurant_id from restaurant_provisioning_requests
                where idempotency_key = :key
                """)
                .param("key", idempotencyKey)
                .query((rs, rowNum) -> new Entry(rs.getString("request_fingerprint"),
                        rs.getObject("restaurant_id", UUID.class)))
                .optional();
    }

    void complete(String idempotencyKey, UUID restaurantId) {
        int updated = jdbc.sql("""
                update restaurant_provisioning_requests set restaurant_id = :restaurantId
                where idempotency_key = :key and restaurant_id is null
                """)
                .param("restaurantId", restaurantId)
                .param("key", idempotencyKey)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("Provisioning ledger entry was not open");
        }
    }
}