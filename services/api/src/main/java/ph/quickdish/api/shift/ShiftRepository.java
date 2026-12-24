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

    /**
     * The restaurant's longest-running open shift, if any. A restaurant may have one open shift per register
     * since {@code V41}, so the few callers that mean "is anything still trading" ask for the oldest one or for
     * {@link #existsByRestaurantIdAndStatus}; a caller that means one drawer names its register.
     */
    Optional<Shift> findFirstByRestaurantIdAndStatusOrderByOpenedAtAsc(UUID restaurantId, ShiftStatus status);

    /**
     * Every shift in one state, which the cash paths read to answer "how many drawers are trading": one is the
     * answer a terminal that named no register may be resolved against, and several is the answer it is refused
     * for.
     */
    List<Shift> findByRestaurantIdAndStatus(UUID restaurantId, ShiftStatus status);

    /** Whether any drawer of this restaurant is still trading, which is the Z-read's gate. */
    boolean existsByRestaurantIdAndStatus(UUID restaurantId, ShiftStatus status);

    /**
     * One register's open shift, locked until the caller's transaction ends. It is the serialisation point of
     * every drawer write: a tender that observed the shift open has committed before the close, which takes the
     * same row, can. The lock is per drawer, which is what lets two counters trade at once.
     *
     * <p>The partial unique index on {@code (restaurant, register)} makes it at most one.
     */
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
