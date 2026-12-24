package ph.quickdish.api.ordering;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Tenant-scoped access to parked carts; every query takes the restaurant id. A discarded cart is left out of every
 * read here rather than by each caller, so no screen can show one by forgetting the filter.
 */
interface HeldCartRepository extends Repository<HeldCart, UUID> {

    HeldCart saveAndFlush(HeldCart cart);

    Optional<HeldCart> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    /** The cart a hold key already parked, if any, so a double-tapped Hold replays it. */
    Optional<HeldCart> findByRestaurantIdAndClientRequestId(UUID restaurantId, UUID clientRequestId);

    boolean existsByRestaurantIdAndRecallClientRequestId(UUID restaurantId, UUID recallClientRequestId);

    boolean existsByRestaurantIdAndDiscardClientRequestId(UUID restaurantId, UUID discardClientRequestId);

    List<HeldCart> findByRestaurantIdAndDiscardedAtIsNullOrderByHeldAtDesc(UUID restaurantId, Pageable pageable);

    long countByRestaurantIdAndDiscardedAtIsNull(UUID restaurantId);

    /**
     * How many carts are actually parked. A cart a terminal has picked up is being worked rather than waiting, so
     * it does not occupy one of the restaurant's hold slots: otherwise a counter that recalled twenty carts over a
     * shift could never park another.
     */
    long countByRestaurantIdAndStateAndDiscardedAtIsNull(UUID restaurantId, HeldCartState state);

    /** One cart, locked until the caller's transaction ends, so two terminals cannot recall the same cart. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from HeldCart c where c.restaurantId = :restaurantId and c.id = :id")
    Optional<HeldCart> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId, @Param("id") UUID id);
}
