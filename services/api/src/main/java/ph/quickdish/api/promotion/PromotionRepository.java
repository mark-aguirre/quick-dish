package ph.quickdish.api.promotion;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to promotion lifecycle rows. */
interface PromotionRepository extends Repository<Promotion, UUID> {

    Promotion save(Promotion promotion);

    Promotion saveAndFlush(Promotion promotion);

    Optional<Promotion> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    List<Promotion> findByRestaurantIdOrderByUpdatedAtDescId(UUID restaurantId);
}
