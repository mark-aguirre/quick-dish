package ph.quickdish.api.tab;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to the tab's audit trail. The rows are append-only, which a database trigger enforces, so
 * there is no update and no delete method here either.
 */
interface TabStaffActionRepository extends Repository<TabStaffAction, UUID> {

    TabStaffAction saveAndFlush(TabStaffAction action);

    /** The act a console key already named, which is what makes a repeated tap a replay rather than a second act. */
    Optional<TabStaffAction> findByRestaurantIdAndClientRequestId(UUID restaurantId, UUID clientRequestId);
}
