package ph.quickdish.api.promotion;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to the immutable component adjustments of an order's promotions. */
interface OrderPromotionAdjustmentRepository extends Repository<OrderPromotionAdjustment, UUID> {

    OrderPromotionAdjustment save(OrderPromotionAdjustment adjustment);

    List<OrderPromotionAdjustment> findByRestaurantIdAndOrderId(UUID restaurantId, UUID orderId);
}
