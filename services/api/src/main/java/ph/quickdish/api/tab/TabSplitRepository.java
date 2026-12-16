package ph.quickdish.api.tab;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped access to split plans; every query takes the restaurant id. */
interface TabSplitRepository extends Repository<TabSplit, UUID> {

    TabSplit saveAndFlush(TabSplit split);

    Optional<TabSplit> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    /** The plan a diner's key already created, which is what makes a double-tapped confirm a replay. */
    Optional<TabSplit> findByRestaurantIdAndClientRequestId(UUID restaurantId, UUID clientRequestId);

    @Query("select s from TabSplit s where s.restaurantId = :restaurantId and s.tabId = :tabId "
            + "and s.cancelledAt is null")
    Optional<TabSplit> findLiveByRestaurantIdAndTabId(@Param("restaurantId") UUID restaurantId,
            @Param("tabId") UUID tabId);
}
