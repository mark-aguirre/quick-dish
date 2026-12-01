package ph.quickdish.api.promotion;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to versioned promotion definitions. */
interface PromotionRevisionRepository extends Repository<PromotionRevision, UUID> {

    PromotionRevision save(PromotionRevision revision);

    PromotionRevision saveAndFlush(PromotionRevision revision);

    Optional<PromotionRevision> findByRestaurantIdAndPromotionIdAndRevisionNumber(
            UUID restaurantId, UUID promotionId, int revisionNumber);

    List<PromotionRevision> findByRestaurantIdAndPromotionIdOrderByRevisionNumberDesc(
            UUID restaurantId, UUID promotionId);
}
