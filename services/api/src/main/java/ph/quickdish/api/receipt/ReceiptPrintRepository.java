package ph.quickdish.api.receipt;

import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Tenant-scoped access to the insert-only print trail of one receipt. */
interface ReceiptPrintRepository extends Repository<ReceiptPrint, UUID> {

    ReceiptPrint saveAndFlush(ReceiptPrint print);

    /** Every print of one receipt, newest first, which is how the console lists them. */
    List<ReceiptPrint> findByRestaurantIdAndReceiptIdOrderByPrintedAtDesc(UUID restaurantId, UUID receiptId);

    /** Whether this receipt was printed before, which is what makes the next copy a reprint. */
    boolean existsByRestaurantIdAndReceiptId(UUID restaurantId, UUID receiptId);
}
