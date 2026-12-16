package ph.quickdish.api.catalog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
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
 * The narrow window through which ordering and the money side move a product's stock. Entities and repositories
 * stay private to this feature, and this is the only writer of {@code products.stock_quantity} outside the staff
 * catalog use cases, so every change to a count goes through one of these two methods.
 *
 * <p>Both must run inside the caller's transaction, which {@link Propagation#MANDATORY} enforces: a decrement and
 * the order it pays for are one decision, and a restore belongs to the cancel or refund that caused it. Both are
 * scoped by restaurant id, so another restaurant's product is simply not there to move.
 *
 * <p><b>Why a single conditional UPDATE.</b> Each product is moved by one statement whose {@code where} clause
 * carries the condition ({@code stock_quantity >= units}). Postgres re-evaluates that clause against the row it
 * actually locked, so two checkouts racing for the last unit cannot both pass it: the second waits for the first
 * to commit, re-reads zero and matches nothing. There is no read-then-write window to lose, which is what a
 * select-then-update would have.
 *
 * <p><b>Why the statements are ordered by product id.</b> Two orders that each name the same two products in
 * opposite order would otherwise deadlock on each other's row locks. Sorting the demands gives every writer one
 * order, so the second simply waits.
 *
 * <p><b>Why the menu-version row is taken in shared mode first.</b> A staff catalog write holds that row
 * exclusively for its whole transaction and sets {@code stock_quantity} through JPA from a row it read earlier, so
 * without this lock an edit could overwrite a decrement that committed in between. Taking it here puts every stock
 * move and every catalog edit in a line, while stock moves of different orders still run together.
 */
@Service
public class ProductStockService {

    private static final Logger LOG = LoggerFactory.getLogger(ProductStockService.class);

    /**
     * Units of one product an order needs, with the name the diner is shown.
     *
     * @param productName the catalog name as it was priced, so a refusal names what the diner is looking at
     */
    public record StockDemand(UUID productId, String productName, int units) {

        public StockDemand {
            Objects.requireNonNull(productId, "productId");
            Objects.requireNonNull(productName, "productName");
            if (units < 1) {
                throw new IllegalArgumentException("A stock demand is at least one unit");
            }
        }
    }

    private final JdbcClient jdbc;
    private final MenuVersions menuVersions;

    ProductStockService(JdbcClient jdbc, MenuVersions menuVersions) {
        this.jdbc = jdbc;
        this.menuVersions = menuVersions;
    }

    /**
     * Takes the units an order needs off every product that tracks stock, or refuses the whole order. An untracked
     * product ({@code stock_quantity is null}) is matched and left alone, so a restaurant that counts nothing sees
     * exactly the behaviour it had before stock existed.
     *
     * <p>Demands for the same product are added up first, which is what makes a bundle or a Buy X Get Y reward
     * decrement the real component item: those arrive as ordinary extra lines naming the same product, and the
     * order needs the sum of them.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409 product-sold-out} when a tracked product
     *         cannot cover its demand; the caller's transaction must roll back, so no order exists
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(TenantId tenant, List<StockDemand> demands) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(demands, "demands");
        if (demands.isEmpty()) {
            return;
        }
        menuVersions.lockShared(tenant);
        int tracked = 0;
        for (StockDemand demand : totalled(demands)) {
            int moved = jdbc.sql("""
                    update products
                       set stock_quantity = case when stock_quantity is null then null
                                                 else stock_quantity - :units end,
                           updated_at = now()
                     where restaurant_id = :tenant and id = :productId and deleted_at is null
                       and (stock_quantity is null or stock_quantity >= :units)
                    """)
                    .param("tenant", tenant.value())
                    .param("productId", demand.productId())
                    .param("units", demand.units())
                    .update();
            if (moved == 0) {
                // The caller priced this product in this transaction, so it exists and is live: the only way the
                // condition can fail is that the tracked count is below what the order asks for.
                int remaining = remaining(tenant, demand.productId());
                LOG.info("An order was refused for stock units={} remaining={}", demand.units(), remaining);
                throw CatalogRules.soldOut(demand.productName(), remaining);
            }
            tracked++;
        }
        LOG.debug("Stock reserved products={}", tracked);
    }

    /**
     * Puts units back on every product that tracks stock. An untracked product is left alone, and so is a
     * soft-deleted one: a dish the restaurant has removed from its catalog has no count worth correcting.
     *
     * <p>The ceiling is applied with {@code least(...)} rather than refused. A restore is the tail of a cancel or a
     * refund that has already been decided, and a count that cannot go above 99,999 is a far better outcome than a
     * cancel that rolls back because a staff member happened to restock to the ceiling first.
     *
     * @param unitsByProduct units to add, by product id; entries of zero or less are ignored
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void restore(TenantId tenant, Map<UUID, Integer> unitsByProduct) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(unitsByProduct, "unitsByProduct");
        List<Map.Entry<UUID, Integer>> ordered = unitsByProduct.entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue() > 0)
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(UUID::toString)))
                .toList();
        if (ordered.isEmpty()) {
            return;
        }
        menuVersions.lockShared(tenant);
        int restored = 0;
        for (Map.Entry<UUID, Integer> entry : ordered) {
            restored += jdbc.sql("""
                    update products
                       set stock_quantity = least(stock_quantity + :units, :ceiling),
                           updated_at = now()
                     where restaurant_id = :tenant and id = :productId and deleted_at is null
                       and stock_quantity is not null
                    """)
                    .param("tenant", tenant.value())
                    .param("productId", entry.getKey())
                    .param("units", entry.getValue())
                    .param("ceiling", CatalogRules.MAX_STOCK)
                    .update();
        }
        LOG.info("Stock restored products={}", restored);
    }

    /** The demands added up per product and sorted by product id, which is the one order every writer uses. */
    private static List<StockDemand> totalled(List<StockDemand> demands) {
        Map<UUID, StockDemand> byProduct = new LinkedHashMap<>();
        for (StockDemand demand : demands) {
            byProduct.merge(demand.productId(), demand,
                    (held, added) -> new StockDemand(held.productId(), held.productName(),
                            held.units() + added.units()));
        }
        List<StockDemand> ordered = new ArrayList<>(byProduct.values());
        ordered.sort(Comparator.comparing(demand -> demand.productId().toString()));
        return ordered;
    }

    /** What is left of one tracked product, for the refusal's own message. Zero when it is no longer there. */
    private int remaining(TenantId tenant, UUID productId) {
        return jdbc.sql("select coalesce(stock_quantity, 0) from products "
                        + "where restaurant_id = :tenant and id = :productId and deleted_at is null")
                .param("tenant", tenant.value())
                .param("productId", productId)
                .query(Integer.class)
                .optional()
                .orElse(0);
    }
}
