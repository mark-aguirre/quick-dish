package ph.quickdish.api.offline;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Tenant-scoped access to the issued catalog snapshots. There is no delete: a snapshot is the record of what a
 * terminal was allowed to price against, and a sale may still name it.
 */
interface CatalogSnapshotRepository extends Repository<CatalogSnapshot, UUID> {

    CatalogSnapshot saveAndFlush(CatalogSnapshot snapshot);

    /** The version a queued command names, whatever state it is in. */
    Optional<CatalogSnapshot> findByRestaurantIdAndVersion(UUID restaurantId, long version);

    /** The highest version this restaurant has ever issued, which the next one follows. */
    Optional<CatalogSnapshot> findFirstByRestaurantIdOrderByVersionDesc(UUID restaurantId);

    /**
     * The live snapshot, locked, so two terminals asking for the catalog at once cannot both issue a new version.
     * The partial unique index allows one live row per restaurant, and this lock is what keeps a race from
     * reaching it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from CatalogSnapshot s where s.restaurantId = :restaurantId and s.retiredAt is null")
    Optional<CatalogSnapshot> lockLiveByRestaurantId(@Param("restaurantId") UUID restaurantId);
}
