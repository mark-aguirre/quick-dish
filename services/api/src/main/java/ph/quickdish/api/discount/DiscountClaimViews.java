package ph.quickdish.api.discount;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.catalog.TaxTreatment;

/** Safe ADMIN response bodies for statutory-claim review. */
public final class DiscountClaimViews {
    private DiscountClaimViews() {
    }

    /**
     * @param customerName in full for a caller holding {@code CLAIM_EVIDENCE_READ}, masked otherwise, and null
     *        once the evidence has been purged
     * @param evidenceState which of those three it is, stated rather than inferred, so no client ever prints a
     *        sentinel string onto a document
     */
    public record ClaimSummary(
            UUID id,
            UUID orderId,
            String orderNumber,
            String tableNumber,
            String chairNumber,
            StatutoryClaimType type,
            StatutoryClaimStatus status,
            long version,
            String customerName,
            ClaimEvidenceState evidenceState,
            String idType,
            String idReferenceMasked,
            Instant submittedAt,
            long payableCentavos,
            String currency) {
    }

    public record ClaimDetail(
            UUID id,
            UUID orderId,
            String orderNumber,
            String tableNumber,
            String chairNumber,
            StatutoryClaimType type,
            StatutoryClaimStatus status,
            long version,
            String customerName,
            ClaimEvidenceState evidenceState,
            String idType,
            String idReferenceMasked,
            Instant submittedAt,
            Instant decidedAt,
            UUID decidedBy,
            String rejectionReason,
            long payableCentavos,
            CalculationView calculation,
            List<ItemView> items,
            String currency) {
        public ClaimDetail {
            items = List.copyOf(items);
        }
    }

    /**
     * The stored calculation of the order under review, in the order its two layers ran: the catalog gross, the
     * merchant promotions that reduced it, and the statutory result of what remained.
     */
    public record CalculationView(
            String calculationVersion,
            String policyVersion,
            boolean provisional,
            long grossCentavos,
            long merchantDiscountCentavos,
            long postPromotionGrossCentavos,
            long eligibleGrossCentavos,
            long eligibleBaseCentavos,
            long vatExemptCentavos,
            long discountCentavos,
            long nonEligibleCentavos,
            long payableCentavos,
            RecordedDiscountSelection selection) {
    }

    public record ItemView(String name, int quantity, long lineTotalCentavos, TaxTreatment taxTreatment,
            boolean statutoryDiscountEligible) {
    }

    public record ClaimPage(List<ClaimSummary> items, int page, int size, long totalElements, int totalPages) {
        public ClaimPage {
            items = List.copyOf(items);
        }
    }
}
