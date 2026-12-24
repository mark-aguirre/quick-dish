package ph.quickdish.api.shift;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Tenant-scoped access to registers. There is no delete: a drawer that took money is a record. */
interface RegisterRepository extends Repository<Register, UUID> {

    Register saveAndFlush(Register register);

    Optional<Register> findByRestaurantIdAndId(UUID restaurantId, UUID id);

    Optional<Register> findByRestaurantIdAndName(UUID restaurantId, String name);

    List<Register> findByRestaurantIdOrderByNameAsc(UUID restaurantId);

    List<Register> findByRestaurantIdAndActiveOrderByNameAsc(UUID restaurantId, boolean active);

    long countByRestaurantId(UUID restaurantId);

    /**
     * One register, locked until the caller's transaction ends. A cash write takes it so a concurrent retirement
     * cannot land between the check that it is live and the write that depends on it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Register r where r.restaurantId = :restaurantId and r.id = :id")
    Optional<Register> lockByRestaurantIdAndId(@Param("restaurantId") UUID restaurantId, @Param("id") UUID id);
}
