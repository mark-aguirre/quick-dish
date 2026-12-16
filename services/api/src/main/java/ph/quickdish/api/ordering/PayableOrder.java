package ph.quickdish.api.ordering;

import java.util.List;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * An order as the payment step sees it: its identity, its fixed total and the lines the customer is charged for. The
 * lines come from the order's immutable snapshots, so they are what the customer saw and the total adds up exactly.
 * It is an in-process value, not a response body.
 *
 * @param orderId internal id
 * @param tenantId the restaurant
 * @param publicId the id the customer sees
 * @param orderNumber readable number such as {@code 20260323-0007}
 * @param status the order's current status
 * @param totalCentavos what the customer owes for food and drink, before the service charge
 * @param merchantDiscountCentavos what the restaurant's promotions took off the order
 * @param serviceChargeCentavos the dine-in service charge on {@code totalCentavos}, zero for a restaurant that
 *        charges none
 * @param lines the charged lines; {@code unitAmountCentavos x quantity} summed equals {@code amountDueCentavos()}
 */
public record PayableOrder(UUID orderId, TenantId tenantId, UUID publicId, String orderNumber, OrderStatus status,
        UUID calculationSnapshotId, long totalCentavos, long merchantDiscountCentavos, long serviceChargeCentavos,
        List<Line> lines) {

    public PayableOrder {
        lines = List.copyOf(lines);
    }

    /** An order no merchant promotion touched and no service charge applies to. */
    public PayableOrder(UUID orderId, TenantId tenantId, UUID publicId, String orderNumber, OrderStatus status,
            UUID calculationSnapshotId, long totalCentavos, List<Line> lines) {
        this(orderId, tenantId, publicId, orderNumber, status, calculationSnapshotId, totalCentavos, 0, 0, lines);
    }

    /** What the provider charges: the food and drink payable plus the service charge on it. */
    public long amountDueCentavos() {
        return Math.addExact(totalCentavos, serviceChargeCentavos);
    }

    /**
     * @param name product name as ordered
     * @param description the chosen options in order, joined for display, or null when there are none
     * @param unitAmountCentavos price of one unit including its chosen options
     * @param quantity how many
     */
    public record Line(String name, String description, long unitAmountCentavos, int quantity) {
    }
}
