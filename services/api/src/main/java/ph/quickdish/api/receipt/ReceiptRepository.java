package ph.quickdish.api.receipt;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/**
 * Tenant-scoped access to issued receipts. There is no update and no delete method: the table is insert-only, and
 * a financial record is never removed by this product.
 */
interface ReceiptRepository extends Repository<Receipt, UUID> {

    Receipt saveAndFlush(Receipt receipt);

    /** The receipt of one order, which the unique key makes at most one. */
    Optional<Receipt> findByRestaurantIdAndOrderId(UUID restaurantId, UUID orderId);

    /** The receipt of one share of a tab, which its own unique key makes at most one. */
    Optional<Receipt> findByRestaurantIdAndTabShareId(UUID restaurantId, UUID tabShareId);

    Optional<Receipt> findByRestaurantIdAndId(UUID restaurantId, UUID id);
}
