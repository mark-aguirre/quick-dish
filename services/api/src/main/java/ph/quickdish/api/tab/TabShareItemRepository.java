package ph.quickdish.api.tab;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to the frozen allocation. The rows are written once, when a plan is priced, and are read
 * again to re-price a share for a refund or a receipt; nothing ever updates one.
 */
interface TabShareItemRepository extends Repository<TabShareItem, UUID> {

    TabShareItem saveAndFlush(TabShareItem item);

    List<TabShareItem> findByRestaurantIdAndShareIdOrderByOrderIdAscOrderItemIdAsc(UUID restaurantId,
            UUID shareId);
}
