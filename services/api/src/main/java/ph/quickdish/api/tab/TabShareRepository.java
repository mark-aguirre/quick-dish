package ph.quickdish.api.tab;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped access to shares; every query takes the restaurant id. */
interface TabShareRepository extends Repository<TabShare, UUID> {

    TabShare saveAndFlush(TabShare share);

    Optional<TabShare> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    List<TabShare> findByRestaurantIdAndSplitIdOrderByShareIndexAsc(UUID restaurantId, UUID splitId);

    List<TabShare> findByRestaurantIdAndTabIdOrderByShareIndexAsc(UUID restaurantId, UUID tabId);

    /** The share, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from TabShare s where s.restaurantId = :restaurantId and s.id = :id")
    Optional<TabShare> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId, @Param("id") UUID id);
}
