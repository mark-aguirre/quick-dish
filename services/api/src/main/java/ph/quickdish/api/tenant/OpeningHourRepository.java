package ph.quickdish.api.tenant;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to published opening hours; every query takes the restaurant id. Like the other
 * repositories it extends the marker {@link Repository}, so no unscoped findById/findAll/deleteById is inherited.
 */
interface OpeningHourRepository extends Repository<OpeningHour, UUID> {

    OpeningHour save(OpeningHour hour);

    List<OpeningHour> findByRestaurantIdOrderByDayOfWeekAscOpensMinuteAsc(UUID restaurantId);

    List<OpeningHour> findByRestaurantIdAndDayOfWeekOrderByOpensMinuteAsc(UUID restaurantId, short dayOfWeek);

    /** Removes every window of this restaurant. Returns how many rows were removed. */
    long deleteByRestaurantId(UUID restaurantId);
}
