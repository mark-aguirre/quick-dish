package ph.quickdish.api.shift;

import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped access to shifts. There is no delete: a counted drawer is a record. */
interface ShiftRepository extends Repository<Shift, UUID> {

    Shift saveAndFlush(Shift shift);

    Optional<Shift> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    Optional<Shift> findByRestaurantIdAndOpenRequestId(UUID restaurantId, UUID openRequestId);

    Optional<Shift> findByRestaurantIdAndCloseRequestId(UUID restaurantId, UUID closeRequestId);

    /** The restaurant's open shift, if any. The partial unique index makes it at most one. */
    Optional<Shift> findByRestaurantIdAndStatus(UUID restaurantId, ShiftStatus status);

    /**
     * The open shift, locked until the caller's transaction ends. It is the serialisation point of every drawer
     * write: a tender that observed the shift open has committed before the close, which takes the same row, can.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Shift s where s.restaurantId = :restaurantId and s.status = 'OPEN'")
    Optional<Shift> lockOpenByRestaurantId(@Param("restaurantId") UUID restaurantId);

    /** One register's open shift, locked. The partial unique index on (restaurant, register) makes it at most one. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Shift s where s.restaurantId = :restaurantId and s.registerId = :registerId"
            + " and s.status = 'OPEN'")
    Optional<Shift> lockOpenByRestaurantIdAndRegisterId(@Param("restaurantId") UUID restaurantId,
            @Param("registerId") UUID registerId);

    /** One register's open shift, read without a lock. */
    @Query("select s from Shift s where s.restaurantId = :restaurantId and s.registerId = :registerId"
            + " and s.status = 'OPEN'")
    Optional<Shift> findOpenByRestaurantIdAndRegisterId(@Param("restaurantId") UUID restaurantId,
            @Param("registerId") UUID registerId);

    List<Shift> findByRestaurantIdAndBusinessDateBetweenOrderByOpenedAtDesc(UUID restaurantId, LocalDate from,
            LocalDate to, Pageable pageable);

    long countByRestaurantIdAndBusinessDateBetween(UUID restaurantId, LocalDate from, LocalDate to);
}
