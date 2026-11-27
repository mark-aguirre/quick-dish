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

    public record OrderableTable(
            TenantId tenantId,
            UUID tableId,
            String tableLabel,
            UUID chairId,
            String chairLabel,
            String restaurantName) {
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
                                .map(RestaurantIdentity::name)
                                .map(name -> new OrderableTable(tenant, table.getId(), table.getLabel(),
                                        chair.getId(), chair.getLabel(), name))));
    }
}
