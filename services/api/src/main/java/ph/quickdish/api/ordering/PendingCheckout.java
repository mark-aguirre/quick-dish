package ph.quickdish.api.ordering;

import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.RecordedDiscountSelection;
import ph.quickdish.api.discount.StatutoryCalculation;
import ph.quickdish.api.discount.StatutoryClaimStatus;

/**
 * Internal result of creating or replaying a checkout order.
 *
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
        String orderToken,
        boolean replayed,
        UUID calculationSnapshotId,
        StatutoryCalculation calculation,
        RecordedDiscountSelection selection,
        StatutoryClaimStatus claimStatus) {

    public boolean awaitingVerification() {
        return claimStatus == StatutoryClaimStatus.PENDING;
    }

    /** Omits the token and claim evidence so neither can reach a log through formatting. */
    @Override
    public String toString() {
        return "PendingCheckout[publicId=%s, orderNumber=%s, status=%s, totalCentavos=%d, replayed=%s, claimStatus=%s]"
                .formatted(publicId, orderNumber, status, totalCentavos, replayed, claimStatus);
    }
}
