package ph.quickdish.api.shift;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to drawer movements. There is no update and no delete method, and the database refuses both
 * by trigger: the table is the drawer's own append-only record.
 */
interface CashMovementRepository extends Repository<CashMovement, UUID> {

    CashMovement saveAndFlush(CashMovement movement);

    Optional<CashMovement> findByRestaurantIdAndClientRequestId(UUID restaurantId, UUID clientRequestId);

    List<CashMovement> findByRestaurantIdAndShiftIdOrderByCreatedAtAsc(UUID restaurantId, UUID shiftId);
}
