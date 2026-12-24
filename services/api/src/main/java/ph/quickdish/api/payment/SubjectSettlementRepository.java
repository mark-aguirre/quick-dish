package ph.quickdish.api.payment;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Tenant-scoped access to settlements; every query takes the restaurant id. There is no delete: a bill that was
 * asked for is a record, whether it was paid or not.
 */
interface SubjectSettlementRepository extends Repository<SubjectSettlement, UUID> {

    SubjectSettlement saveAndFlush(SubjectSettlement settlement);

    @Query("select s from SubjectSettlement s where s.restaurantId = :restaurantId and s.orderId = :orderId")
    Optional<SubjectSettlement> findByRestaurantIdAndOrderId(@Param("restaurantId") UUID restaurantId,
            @Param("orderId") UUID orderId);

    @Query("select s from SubjectSettlement s where s.restaurantId = :restaurantId"
            + " and s.tabShareId = :tabShareId")
    Optional<SubjectSettlement> findByRestaurantIdAndTabShareId(@Param("restaurantId") UUID restaurantId,
            @Param("tabShareId") UUID tabShareId);

    /**
     * One order's settlement, locked (SELECT ... FOR UPDATE) until the caller's transaction ends. This lock is
     * what serialises two cashiers tendering against the same bill at the same moment.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SubjectSettlement s where s.restaurantId = :restaurantId and s.orderId = :orderId")
    Optional<SubjectSettlement> lockByRestaurantIdAndOrderId(@Param("restaurantId") UUID restaurantId,
            @Param("orderId") UUID orderId);

    /** One share's settlement, locked. Two diners paying two shares of one bill never contend. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SubjectSettlement s where s.restaurantId = :restaurantId"
            + " and s.tabShareId = :tabShareId")
    Optional<SubjectSettlement> lockByRestaurantIdAndTabShareId(@Param("restaurantId") UUID restaurantId,
            @Param("tabShareId") UUID tabShareId);

    /** One settlement by its own id, locked, for the allocation that already resolved its subject. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SubjectSettlement s where s.restaurantId = :restaurantId and s.id = :id")
    Optional<SubjectSettlement> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId,
            @Param("id") UUID id);
}
