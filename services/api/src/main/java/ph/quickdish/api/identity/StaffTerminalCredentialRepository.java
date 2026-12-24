package ph.quickdish.api.identity;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped access to terminal re-entry codes. One row per member, looked up only with the restaurant. */
interface StaffTerminalCredentialRepository extends Repository<StaffTerminalCredential, UUID> {

    StaffTerminalCredential saveAndFlush(StaffTerminalCredential credential);

    Optional<StaffTerminalCredential> findByRestaurantIdAndStaffUserId(UUID restaurantId, UUID staffUserId);

    /**
     * One member's code, locked until the caller's transaction ends, so two attempts at the same terminal are
     * counted one after the other rather than both against the same stale counter.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from StaffTerminalCredential c where c.restaurantId = :restaurantId"
            + " and c.staffUserId = :staffUserId")
    Optional<StaffTerminalCredential> lockByRestaurantIdAndStaffUserId(@Param("restaurantId") UUID restaurantId,
            @Param("staffUserId") UUID staffUserId);
}
