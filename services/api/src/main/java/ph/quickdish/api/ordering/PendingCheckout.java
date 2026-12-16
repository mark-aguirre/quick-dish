package ph.quickdish.api.ordering;

import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.RecordedDiscountSelection;
import ph.quickdish.api.discount.StatutoryCalculation;
import ph.quickdish.api.discount.StatutoryClaimStatus;

/**
 * Internal result of creating or replaying a checkout order.
 *
 * @param totalCentavos what the order owes for food and drink, which is the calculation's payable
 * @param serviceChargeRateBasisPoints the rate the order snapshotted at creation; zero when the restaurant
 *        charges no service charge
 * @param serviceChargeCentavos the service charge on {@code totalCentavos}
 * @param selection which of the two alternative benefits the order's claim was calculated with, or null when the
 *        order carries no claim
 */
public record PendingCheckout(
        UUID orderId,
        TenantId tenantId,
        UUID publicId,
        String orderNumber,
        OrderStatus status,
        long totalCentavos,
        int serviceChargeRateBasisPoints,
        long serviceChargeCentavos,
        String orderToken,
        boolean replayed,
        UUID calculationSnapshotId,
        StatutoryCalculation calculation,
        RecordedDiscountSelection selection,
        StatutoryClaimStatus claimStatus) {

    public boolean awaitingVerification() {
        return claimStatus == StatutoryClaimStatus.PENDING;
    }

    /** What the diner pays: the food and drink payable plus the service charge on it. */
    public long amountDueCentavos() {
        return Math.addExact(totalCentavos, serviceChargeCentavos);
    }

    /** Omits the token and claim evidence so neither can reach a log through formatting. */
    @Override
    public String toString() {
        return ("PendingCheckout[publicId=%s, orderNumber=%s, status=%s, totalCentavos=%d, "
                + "serviceChargeCentavos=%d, replayed=%s, claimStatus=%s]")
                .formatted(publicId, orderNumber, status, totalCentavos, serviceChargeCentavos, replayed,
                        claimStatus);
    }
}
