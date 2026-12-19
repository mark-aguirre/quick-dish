package ph.quickdish.api.payment;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.util.UUID;

/** The answer to a tender at the counter. Immutable, and it carries no provider reference, because there is none. */
public final class CashPaymentViews {

    private CashPaymentViews() {
    }

    /** What the cash settled: one order, or one share of a table's tab. */
    public enum SubjectKind {
        ORDER,
        TAB_SHARE
    }

    /**
     * A tender that settled an order or a share: what was owed, what was handed over and what was given back. It is
     * what a receipt's cash block prints and what a drawer count reconciles against.
     *
     * @param orderNumber the order this settled, or null for a share
     * @param paymentReference the restaurant's own reference for the share this settled, or null for an order. It
     *        is never a provider identifier and never a secret
     * @param changeCentavos {@code tenderedCentavos - amountDueCentavos}; zero is a tender with no change
     * @param subjectStatus where the subject now stands: {@code NEW} for an order just released to the kitchen, or
     *        {@code PAID} for a settled share
     * @param receiptAvailable true once money has arrived, which is the only gate on a receipt. This operation
     *        never issues or prints one
     * @param replayed true when this request key had already taken the tender and nothing was collected now. It
     *        is not part of the response body — the {@code 200} rather than the {@code 201} is what says it — and
     *        exists so the controller can choose between the two
     */
    public record CashPayment(
            UUID paymentId,
            SubjectKind subjectKind,
            String orderNumber,
            String paymentReference,
            long amountDueCentavos,
            long tenderedCentavos,
            long changeCentavos,
            Instant paidAt,
            String subjectStatus,
            boolean receiptAvailable,
            @JsonIgnore boolean replayed) {
    }
}
