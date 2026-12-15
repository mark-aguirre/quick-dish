package ph.quickdish.api.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to categories. Every query takes the restaurant id explicitly and only returns rows that
 * are not soft-deleted. It extends the marker {@link Repository} so no unscoped findById/findAll is inherited.
 */
interface CategoryRepository extends Repository<Category, UUID> {
    Category save(Category category);

    Category saveAndFlush(Category category);

    Optional<Category> findByIdAndRestaurantIdAndDeletedAtIsNull(UUID id, UUID restaurantId);

    Page<Category> findByRestaurantIdAndDeletedAtIsNull(UUID restaurantId, Pageable pageable);

    List<Category> findByRestaurantIdAndAvailableTrueAndDeletedAtIsNull(UUID restaurantId, Sort sort);

    /** The live categories routed to one station; what returning them to the default station starts from. */
    List<Category> findByRestaurantIdAndStationIdAndDeletedAtIsNull(UUID restaurantId, UUID stationId);

    /** The available, live categories among the given ids; used to price an order. */
    List<Category> findByRestaurantIdAndIdInAndAvailableTrueAndDeletedAtIsNull(UUID restaurantId, Collection<UUID> ids);
}