package ph.quickdish.api.shift;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to stored Z-reads. There is no update and no delete method, and the database refuses both
 * by trigger: a Z-read is taken once and never changes.
 */
interface ZReadRepository extends Repository<ZRead, UUID> {

    ZRead saveAndFlush(ZRead read);

    Optional<ZRead> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    Optional<ZRead> findByRestaurantIdAndClientRequestId(UUID restaurantId, UUID clientRequestId);

    /** The restaurant's latest read, which is what locks a business date and what the next window chains from. */
    Optional<ZRead> findFirstByRestaurantIdOrderByBusinessDateDesc(UUID restaurantId);

    List<ZRead> findByRestaurantIdAndBusinessDateBetweenOrderByBusinessDateDesc(UUID restaurantId, LocalDate from,
            LocalDate to, Pageable pageable);

    long countByRestaurantIdAndBusinessDateBetween(UUID restaurantId, LocalDate from, LocalDate to);
}
