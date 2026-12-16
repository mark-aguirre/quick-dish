package ph.quickdish.api.tab;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Tenant-scoped access to tabs; every query takes the restaurant id. No unscoped {@code findById} is inherited, so
 * another restaurant's tab is not reachable at all. Finding a tab from a diner's token is deliberately not here: it
 * starts from the token's hash and has no tenant yet, so it is one hand-written statement in {@link TabStore},
 * exactly as the order status route already does it.
 */
interface TabRepository extends Repository<Tab, UUID> {

    Tab saveAndFlush(Tab tab);

    Optional<Tab> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    Optional<Tab> findByRestaurantIdAndPublicId(UUID restaurantId, UUID publicId);

    /** The tab, locked (SELECT ... FOR UPDATE) until the surrounding transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Tab t where t.restaurantId = :restaurantId and t.id = :id")
    Optional<Tab> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId, @Param("id") UUID id);

    /**
     * The table's live tab, locked. Opening or joining is one decision taken under this lock, and the partial
     * unique index is the backstop that stops two writers from both opening one.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Tab t where t.restaurantId = :restaurantId and t.tableId = :tableId "
            + "and t.status <> ph.quickdish.api.tab.TabStatus.CLOSED")
    Optional<Tab> lockLiveByRestaurantIdAndTableId(@Param("restaurantId") UUID restaurantId,
            @Param("tableId") UUID tableId);

    /** The table's live tab, read without a lock, which is what a move's target check needs. */
    @Query("select t from Tab t where t.restaurantId = :restaurantId and t.tableId = :tableId "
            + "and t.status <> ph.quickdish.api.tab.TabStatus.CLOSED")
    Optional<Tab> findLiveByRestaurantIdAndTableId(@Param("restaurantId") UUID restaurantId,
            @Param("tableId") UUID tableId);
}
