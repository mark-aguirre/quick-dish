package ph.quickdish.api.tenant;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Tenant-scoped access to published opening hours; every query takes the restaurant id. Like the other
 * repositories it extends the marker {@link Repository}, so no unscoped findById/findAll/deleteById is inherited.
 */
interface OpeningHourRepository extends Repository<OpeningHour, UUID> {

    OpeningHour save(OpeningHour hour);

    List<OpeningHour> findByRestaurantIdOrderByDayOfWeekAscOpensMinuteAsc(UUID restaurantId);

    List<OpeningHour> findByRestaurantIdAndDayOfWeekOrderByOpensMinuteAsc(UUID restaurantId, short dayOfWeek);

    /**
     * Removes every window of this restaurant and returns how many rows were removed. It is a statement, not a
     * queued entity removal, so a save that replaces a week really deletes the old rows before it inserts the new
     * ones. A queued removal would be flushed after the inserts, and a window that only changed its closing time
     * would then collide with itself on {@code (restaurant_id, day_of_week, opens_minute)}.
     */
    @Modifying(flushAutomatically = true)
    @Query("delete from OpeningHour h where h.restaurantId = :restaurantId")
    int deleteByRestaurantId(@Param("restaurantId") UUID restaurantId);
}
