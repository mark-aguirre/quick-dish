package ph.quickdish.api.payment;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.payment.CashPaymentViews.SubjectKind;
import ph.quickdish.api.payment.StaffPaymentViews.CashCollector;

/**
 * What a bill owes and every tender against it, as the counter reads them. Immutable, and no body carries a
 * provider identifier, a checkout URL, a credential or a diner's name.
 *
 * <p>A single-tender sale answers with exactly one allocation, which is why nothing about an undivided sale
 * changes: mixed tender is several of these, not a different shape.
 */
public final class SettlementViews {

    private SettlementViews() {
    }

    /** Which kind of bill a settlement belongs to, in the spelling the URL uses. */
    public enum SubjectPath {
        ORDERS,
        SHARES;

        /** The subject this path segment names, in the spelling every response body uses. */
        public SubjectKind kind() {
            return this == ORDERS ? SubjectKind.ORDER : SubjectKind.TAB_SHARE;
        }
    }

    /**
     * One tender against a bill.
     *
     * @param amountCentavos how much of the bill this tender settles, which for cash is not what was handed over
     * @param tenderedCentavos what the customer handed over for a cash tender; null for a provider tender
     * @param changeCentavos change given back, computed against this allocation alone and never against the whole
     *        bill; null for a provider tender
     * @param paidAt when it settled. For a provider tender that is when its verified webhook arrived
     */
    public record PaymentAllocation(UUID paymentId, PaymentStatus status, String method, long amountCentavos,
            Long tenderedCentavos, Long changeCentavos, CashCollector collectedBy, Instant createdAt,
            Instant paidAt) {
    }

    /**
     * What one bill owes, what has been tendered against it and what is left.
     *
     * @param subjectLabel the order number, or the tab's own reference for the share. Never a diner's name
     * @param remainingCentavos the server's own subtraction, never a client's. It can never be negative: the
     *        database makes a settlement above the amount due unrepresentable
     */
    public record SubjectSettlementView(SubjectKind subjectKind, UUID subjectId, String subjectLabel,
            long amountDueCentavos, long settledCentavos, long remainingCentavos, SettlementStatus status,
            List<PaymentAllocation> allocations) {
    }

    /** The tender that was taken, and the bill as it now stands. */
    public record CashAllocationView(PaymentAllocation allocation, SubjectSettlementView settlement) {
    }

    /**
     * The hosted checkout opened for one allocation. The bill stays unsettled until that allocation's verified
     * webhook arrives, because the provider is the authority on whether it was paid.
     *
     * @param checkoutUrl where the customer pays. It is a capability, so it is never logged and never returned by
     *        any staff query other than the one that created it
     */
    public record OnlineAllocationStart(UUID paymentId, long amountCentavos, String checkoutUrl, Instant expiresAt,
            SubjectSettlementView settlement) {
    }
}
