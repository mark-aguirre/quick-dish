package ph.quickdish.api.kitchen;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to kitchen stations; every query takes the restaurant id and reads live rows only. It
 * extends {@link Repository} rather than {@code CrudRepository} on purpose: the inherited
 * {@code findById}/{@code findAll}/{@code deleteById} would bypass the restaurant filter.
 */
interface KitchenStationRepository extends Repository<KitchenStation, UUID> {

    KitchenStation saveAndFlush(KitchenStation station);

    List<KitchenStation> findByRestaurantIdAndDeletedAtIsNullOrderByDisplayPositionAscCreatedAtAscIdAsc(
            UUID restaurantId);

    Optional<KitchenStation> findByIdAndRestaurantIdAndDeletedAtIsNull(UUID id, UUID restaurantId);

    boolean existsByRestaurantIdAndNameIgnoreCaseAndDeletedAtIsNull(UUID restaurantId, String name);

    boolean existsByRestaurantIdAndNameIgnoreCaseAndDeletedAtIsNullAndIdNot(UUID restaurantId, String name, UUID id);

    int countByRestaurantIdAndDeletedAtIsNull(UUID restaurantId);
}
