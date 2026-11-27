package ph.quickdish.api.diningtable;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/** Tenant- and table-scoped chair persistence. Public token resolution remains in {@link SceneTokenService}. */
interface DiningChairRepository extends Repository<DiningChair, UUID> {

    DiningChair save(DiningChair chair);

    DiningChair saveAndFlush(DiningChair chair);

    Optional<DiningChair> findByIdAndTableIdAndRestaurantId(UUID id, UUID tableId, UUID restaurantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<DiningChair> findWithLockByIdAndTableIdAndRestaurantId(UUID id, UUID tableId, UUID restaurantId);

    @Lock(LockModeType.PESSIMISTIC_READ)
    Optional<DiningChair> findWithShareLockByIdAndTableIdAndRestaurantId(UUID id, UUID tableId, UUID restaurantId);

    List<DiningChair> findByTableIdAndRestaurantIdAndArchivedAtIsNullOrderByDisplayOrderAscIdAsc(
            UUID tableId, UUID restaurantId);

    boolean existsByRestaurantIdAndTableIdAndLabelIgnoreCase(UUID restaurantId, UUID tableId, String label);

    boolean existsByRestaurantIdAndTableIdAndLabelIgnoreCaseAndIdNot(
            UUID restaurantId, UUID tableId, String label, UUID id);
}
