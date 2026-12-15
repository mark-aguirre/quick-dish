package ph.quickdish.api.receipt;

import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The one thing the order payloads read of this feature: the number of an order's receipt, which a staff order
 * detail shows and which is null until the receipt is issued.
 *
 * <p>It depends on nothing but this feature's own repository, so the order payloads can read it while this feature
 * reads the order rows, with no cycle between the two.
 */
@Service
public class OrderReceiptQuery {

    private final ReceiptRepository receipts;

    OrderReceiptQuery(ReceiptRepository receipts) {
        this.receipts = receipts;
    }

    /** The order's receipt number, or null when none has been issued yet. */
    @Transactional(readOnly = true)
    public String receiptNumber(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return receipts.findByRestaurantIdAndOrderId(tenant.value(), orderId)
                .map(Receipt::getReceiptNumber)
                .orElse(null);
    }
}
