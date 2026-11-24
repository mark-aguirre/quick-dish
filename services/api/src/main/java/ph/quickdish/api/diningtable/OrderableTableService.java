package ph.quickdish.api.diningtable;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.RestaurantDirectory;
import ph.quickdish.api.tenant.RestaurantDirectory.RestaurantIdentity;

/**
 * The narrow window through which checkout confirms, inside its own transaction, that a table can still take an order.
 *
 * <p>A {@link TableResolution} is a fact from an earlier request; the table or its restaurant may have been switched
 * off since. This service reads the table row again for the resolved restaurant, takes a shared lock on it and on the
 * restaurant row until the caller's transaction ends, and returns the names as they are now. Staff switching the table
 * off (or an operator the restaurant) is a write of the same row, so it either commits before this read, and the order
 * is refused, or waits for the order to commit. Concurrent checkouts share the lock and do not wait for each other.
 */
@Service
public class OrderableTableService {
    private final DiningTableRepository tables;
    private final RestaurantDirectory restaurants;

    OrderableTableService(DiningTableRepository tables, RestaurantDirectory restaurants) {
        this.tables = tables;
        this.restaurants = restaurants;
    }

    /**
     * What checkout stores about the table: values read now, under lock, never copied from the earlier resolution.
     *
     * @param tenantId the restaurant that owns the table
     * @param tableId the table
     * @param tableLabel the table's current label
     * @param restaurantName the restaurant's current display name
     */
    public record OrderableTable(TenantId tenantId, UUID tableId, String tableLabel, String restaurantName) {
    }

    /**
     * @param tenant the restaurant of the resolved table
     * @param tableId the resolved table
     * @return the table when it exists in that restaurant, is active, and its restaurant is active; otherwise empty
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<OrderableTable> lockForOrder(TenantId tenant, UUID tableId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tableId, "tableId");
        return tables.findWithShareLockByIdAndRestaurantId(tableId, tenant.value())
                .filter(DiningTable::isActive)
                .flatMap(table -> restaurants.lockActiveIdentity(tenant)
                        .map(RestaurantIdentity::name)
                        .map(name -> new OrderableTable(tenant, table.getId(), table.getLabel(), name)));
    }
}
