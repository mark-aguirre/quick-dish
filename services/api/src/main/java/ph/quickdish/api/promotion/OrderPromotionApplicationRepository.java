package ph.quickdish.api.promotion;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to the immutable promotion applications of an order. */
interface OrderPromotionApplicationRepository extends Repository<OrderPromotionApplication, UUID> {

    OrderPromotionApplication saveAndFlush(OrderPromotionApplication application);

    List<OrderPromotionApplication> findByRestaurantIdAndOrderIdOrderByPositionAsc(UUID restaurantId, UUID orderId);
}
