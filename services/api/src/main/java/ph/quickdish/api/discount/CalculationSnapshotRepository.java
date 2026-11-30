package ph.quickdish.api.discount;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to immutable calculation snapshots. */
interface CalculationSnapshotRepository extends Repository<CalculationSnapshot, UUID> {

    CalculationSnapshot saveAndFlush(CalculationSnapshot snapshot);

    Optional<CalculationSnapshot> findByIdAndRestaurantId(UUID id, UUID restaurantId);
}
