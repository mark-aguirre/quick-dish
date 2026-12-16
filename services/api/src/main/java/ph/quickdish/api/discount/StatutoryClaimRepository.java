package ph.quickdish.api.discount;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped claim persistence; no unscoped id lookup is exposed. */
interface StatutoryClaimRepository extends Repository<StatutoryClaim, UUID> {

    StatutoryClaim saveAndFlush(StatutoryClaim claim);

    boolean existsByRestaurantIdAndOrderId(UUID restaurantId, UUID orderId);

    Optional<StatutoryClaim> findByRestaurantIdAndOrderId(UUID restaurantId, UUID orderId);

    /** The claim made on one share of a tab, which the unique key makes at most one. */
    Optional<StatutoryClaim> findByRestaurantIdAndTabShareId(UUID restaurantId, UUID tabShareId);

    Optional<StatutoryClaim> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    Page<StatutoryClaim> findByRestaurantIdAndStatus(
            UUID restaurantId, StatutoryClaimStatus status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from StatutoryClaim c where c.id = :id and c.restaurantId = :restaurantId")
    Optional<StatutoryClaim> lockByIdAndRestaurantId(
            @Param("id") UUID id, @Param("restaurantId") UUID restaurantId);
}
