package ph.quickdish.api.tenant;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Credential rows are always addressed by restaurant. Like the other repositories it extends the
 * marker {@link Repository}, so no unscoped findById/findAll/deleteById is inherited.
 */
interface RestaurantPaymentCredentialRepository extends Repository<RestaurantPaymentCredential, UUID> {

    RestaurantPaymentCredential save(RestaurantPaymentCredential credential);

    Optional<RestaurantPaymentCredential> findByRestaurantIdAndEnvironment(
            UUID restaurantId, PaymentEnvironment environment);
}