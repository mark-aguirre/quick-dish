package ph.quickdish.api.offline;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped access to queued offline acts. There is no delete: a refused sale is a record of a refusal. */
interface OfflineCommandRepository extends Repository<OfflineCommand, UUID> {

    OfflineCommand saveAndFlush(OfflineCommand command);

    /** Read first on every sync, so a resent batch replays its decisions rather than applying them again. */
    Optional<OfflineCommand> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    List<OfflineCommand> findByRestaurantIdAndStateOrderByCreatedAtDesc(UUID restaurantId,
            OfflineCommandState state, Pageable pageable);

    long countByRestaurantIdAndState(UUID restaurantId, OfflineCommandState state);

    long countByRestaurantIdAndRegisterIdAndState(UUID restaurantId, UUID registerId, OfflineCommandState state);

    /** One command, locked, so two concurrent syncs of one batch cannot both decide it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from OfflineCommand c where c.restaurantId = :restaurantId and c.id = :id")
    Optional<OfflineCommand> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId,
            @Param("id") UUID id);
}
