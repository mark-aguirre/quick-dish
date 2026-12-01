package ph.quickdish.api.catalog;

import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The per-restaurant, monotonic menu version. Every catalog mutation first calls {@link #lock}, which takes the
 * restaurant's version row for the rest of the transaction, so catalog changes of one restaurant run one at a time
 * and versions are handed out in commit order. A mutation that actually changed something then calls {@link #bump}
 * as its last step; the increment commits or rolls back together with the change itself. Checkout takes the same row in
 * shared mode ({@link #lockShared}) before it prices an order.
 */
@Component
class MenuVersions {
    private final JdbcClient jdbc;

    MenuVersions(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Takes the restaurant's version row (creating it at 0 on first use) until the transaction ends. */
    void lock(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        requireTransaction();
        jdbc.sql("insert into restaurant_menu_versions (restaurant_id, version) values (:restaurantId, 0) "
                + "on conflict (restaurant_id) do nothing")
                .param("restaurantId", tenant.value())
                .update();
        jdbc.sql("select version from restaurant_menu_versions where restaurant_id = :restaurantId for update")
                .param("restaurantId", tenant.value())
                .query(Long.class)
                .single();
    }

    /**
     * Takes the restaurant's version row in shared mode until the transaction ends (creating it at 0 on first use) and
     * returns the committed version. A catalog mutation holds the same row exclusively ({@link #lock}), so while this
     * transaction runs no catalog change can commit, and every catalog read it makes sees one committed menu. Several
     * shared holders do not wait for each other.
     *
     * <p>A read-only transaction cannot take the row at all: PostgreSQL refuses both the seeding insert and
     * {@code select for share} there. Such a caller is the advisory cart quote, which writes nothing and only
     * previews a price; it is given the committed version without the lock, and 0 for a restaurant whose menu was
     * never changed. The order itself is still priced by checkout under the real lock, so nothing a quote reads can
     * decide what a diner is charged.
     */
    long lockShared(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        requireTransaction();
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            return current(tenant);
        }
        jdbc.sql("insert into restaurant_menu_versions (restaurant_id, version) values (:restaurantId, 0) "
                + "on conflict (restaurant_id) do nothing")
                .param("restaurantId", tenant.value())
                .update();
        return jdbc.sql("select version from restaurant_menu_versions where restaurant_id = :restaurantId for share")
                .param("restaurantId", tenant.value())
                .query(Long.class)
                .single();
    }

    /** Raises the version by one and returns the new value. The row must have been locked by {@link #lock}. */
    long bump(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        requireTransaction();
        return jdbc.sql("update restaurant_menu_versions set version = version + 1, updated_at = now() "
                + "where restaurant_id = :restaurantId returning version")
                .param("restaurantId", tenant.value())
                .query(Long.class)
                .single();
    }

    /** The current version; 0 for a restaurant whose menu was never changed. */
    long current(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        return jdbc.sql("select version from restaurant_menu_versions where restaurant_id = :restaurantId")
                .param("restaurantId", tenant.value())
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    /** The lock and the increment only mean something inside the caller's transaction, so refuse to run outside one. */
    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The menu version can only be changed inside a transaction");
        }
    }
}
