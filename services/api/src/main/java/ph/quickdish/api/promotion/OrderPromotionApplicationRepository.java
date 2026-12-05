package ph.quickdish.api.promotion;

import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to the immutable promotion applications of an order. Reads go through
 * {@code PromotionApplicationService}'s JdbcClient projection instead, because the granted flag joins
 * promotion_reservations, a table this entity has no relationship to.
 */
interface OrderPromotionApplicationRepository extends Repository<OrderPromotionApplication, UUID> {

    OrderPromotionApplication saveAndFlush(OrderPromotionApplication application);
}
