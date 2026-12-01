package ph.quickdish.api.promotion;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to promotion revision targets. */
interface PromotionTargetRepository extends Repository<PromotionTarget, UUID> {

    PromotionTarget save(PromotionTarget target);

    List<PromotionTarget> findByRestaurantIdAndPromotionIdAndRevisionNumber(
            UUID restaurantId, UUID promotionId, int revisionNumber);

    void deleteByRestaurantIdAndPromotionIdAndRevisionNumber(
            UUID restaurantId, UUID promotionId, int revisionNumber);
}
