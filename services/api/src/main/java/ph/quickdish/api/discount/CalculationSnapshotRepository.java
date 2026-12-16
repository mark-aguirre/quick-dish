package ph.quickdish.api.discount;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to immutable calculation snapshots. */
interface CalculationSnapshotRepository extends Repository<CalculationSnapshot, UUID> {

    CalculationSnapshot saveAndFlush(CalculationSnapshot snapshot);

    Optional<CalculationSnapshot> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    /**
     * The newest calculation written for one share of a tab. A share has no order to hold the pointer an order
     * keeps, so its current calculation is the last one written for it.
     */
    Optional<CalculationSnapshot> findFirstByRestaurantIdAndTabShareIdOrderByCreatedAtDesc(UUID restaurantId,
            UUID tabShareId);
}
