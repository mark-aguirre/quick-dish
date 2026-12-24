package ph.quickdish.api.printing;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped access to print jobs. There is no delete: an attempt that was made was made. */
interface PrintJobRepository extends Repository<PrintJob, UUID> {

    PrintJob saveAndFlush(PrintJob job);

    Optional<PrintJob> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    /** Read first on every queue, so a double-tapped Print replays its job rather than queueing a second one. */
    Optional<PrintJob> findByRestaurantIdAndClientRequestId(UUID restaurantId, UUID clientRequestId);

    List<PrintJob> findByRestaurantIdAndReceiptIdOrderByCreatedAtDesc(UUID restaurantId, UUID receiptId);

    List<PrintJob> findByRestaurantIdAndOrderIdOrderByCreatedAtDesc(UUID restaurantId, UUID orderId);

    long countByRestaurantIdAndRegisterIdAndState(UUID restaurantId, UUID registerId, PrintJobState state);

    /** One job, locked, so two reports of the same attempt cannot both raise its count. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from PrintJob j where j.restaurantId = :restaurantId and j.id = :id")
    Optional<PrintJob> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId, @Param("id") UUID id);
}
