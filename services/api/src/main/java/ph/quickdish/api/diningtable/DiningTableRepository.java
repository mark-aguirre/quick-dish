package ph.quickdish.api.diningtable;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to dining tables; every query takes the restaurant id. Looking a table up by scene token is
 * deliberately not here: that cross-tenant lookup is {@link SceneTokenService#resolve}, the single place where a
 * public request becomes a tenant.
 */
interface DiningTableRepository extends Repository<DiningTable, UUID> {

    DiningTable saveAndFlush(DiningTable table);

    Optional<DiningTable> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    /** Same lookup, holding the row lock until the transaction ends so token replacements run one at a time. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<DiningTable> findWithLockByIdAndRestaurantId(UUID id, UUID restaurantId);

    /**
     * Same lookup, holding a shared row lock until the transaction ends: the table cannot be switched off underneath
     * it.
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    Optional<DiningTable> findWithShareLockByIdAndRestaurantId(UUID id, UUID restaurantId);

    Page<DiningTable> findByRestaurantId(UUID restaurantId, Pageable pageable);

    boolean existsByRestaurantIdAndLabelIgnoreCase(UUID restaurantId, String label);

    boolean existsByRestaurantIdAndLabelIgnoreCaseAndIdNot(UUID restaurantId, String label, UUID id);
}
