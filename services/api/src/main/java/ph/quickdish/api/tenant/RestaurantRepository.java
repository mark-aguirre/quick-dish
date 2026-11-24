package ph.quickdish.api.tenant;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/**
 * Restaurants are the tenants themselves, so lookups are by slug (login, provisioning) or id.
 * It extends the marker {@link Repository}, not CrudRepository, to expose only what is listed.
 */
public interface RestaurantRepository extends Repository<Restaurant, UUID> {

    Restaurant save(Restaurant restaurant);

    Restaurant saveAndFlush(Restaurant restaurant);

    Optional<Restaurant> findById(UUID id);

    Optional<Restaurant> findBySlug(String normalizedSlug);

    /**
     * Same lookup by id, holding a shared row lock until the transaction ends: the restaurant cannot be switched off
     * underneath it.
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    Optional<Restaurant> findWithShareLockById(UUID id);
}
