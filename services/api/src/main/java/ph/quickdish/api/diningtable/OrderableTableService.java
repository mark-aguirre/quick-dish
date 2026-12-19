package ph.quickdish.api.diningtable;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.OrderingMode;
import ph.quickdish.api.tenant.RestaurantDirectory;

/** Revalidates and locks the exact table/chair relationship immediately before an order is stored. */
@Service
public class OrderableTableService {
    private final DiningTableRepository tables;
    private final DiningChairRepository chairs;
    private final RestaurantDirectory restaurants;

    OrderableTableService(DiningTableRepository tables, DiningChairRepository chairs,
            RestaurantDirectory restaurants) {
        this.tables = tables;
        this.chairs = chairs;
        this.restaurants = restaurants;
    }

    /**
     * @param acceptingOrders the restaurant's pause switch as read under the lock this service holds, so a caller
     *        can refuse a new order without another query and without a race
     * @param pauseNote the restaurant's own diner-facing message, or null for the default one
     * @param serviceChargeRateBasisPoints the service charge rate as read under that same lock, so the order
     *        snapshots the rate in force without another query and without a race
     * @param orderingMode which payment model the restaurant runs, carried out of that same locked row: a tab
     *        opened in this transaction snapshots the rate and the mode the diners sat down under
     */
    public record OrderableTable(
            TenantId tenantId,
            UUID tableId,
            String tableLabel,
            UUID chairId,
            String chairLabel,
            String restaurantName,
            boolean acceptingOrders,
            String pauseNote,
            int serviceChargeRateBasisPoints,
            OrderingMode orderingMode) {
    }

    /**
     * The same revalidation for an order that names a place but no chair, which is every staff-entered order: a
     * cashier names a table of the dining room, or the counter service point a takeout sale is sold at. It takes
     * the same shared locks in the same order (the table, then the restaurant) and reads the same four facts — the
     * ordering pause and its note, the ordering mode and the snapshotted service-charge rate — so a staff order
     * and a diner's order of the same table are decided from the same row.
     *
     * @return the place, with a null chair id and label, or empty when the table is not this restaurant's or is
     *         switched off
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<OrderableTable> lockForOrder(TenantId tenant, UUID tableId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tableId, "tableId");
        return tables.findWithShareLockByIdAndRestaurantId(tableId, tenant.value())
                .filter(DiningTable::isActive)
                .flatMap(table -> restaurants.lockActiveIdentity(tenant)
                        .map(identity -> new OrderableTable(tenant, table.getId(), table.getLabel(), null, null,
                                identity.name(), identity.acceptingOrders(), identity.pauseNote(),
                                identity.serviceChargeRateBasisPoints(), identity.orderingMode())));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<OrderableTable> lockForOrder(TableResolution resolved) {
        Objects.requireNonNull(resolved, "resolved");
        TenantId tenant = Objects.requireNonNull(resolved.tenantId(), "tenant");
        UUID tableId = Objects.requireNonNull(resolved.tableId(), "tableId");
        UUID chairId = Objects.requireNonNull(resolved.chairId(), "chairId");
        return tables.findWithShareLockByIdAndRestaurantId(tableId, tenant.value())
                .filter(DiningTable::isActive)
                .flatMap(table -> chairs.findWithShareLockByIdAndTableIdAndRestaurantId(
                                chairId, tableId, tenant.value())
                        .filter(chair -> !chair.isArchived() && chair.isOrderingEnabled())
                        .flatMap(chair -> restaurants.lockActiveIdentity(tenant)
                                .map(identity -> new OrderableTable(tenant, table.getId(), table.getLabel(),
                                        chair.getId(), chair.getLabel(), identity.name(),
                                        identity.acceptingOrders(), identity.pauseNote(),
                                        identity.serviceChargeRateBasisPoints(), identity.orderingMode()))));
    }
}
