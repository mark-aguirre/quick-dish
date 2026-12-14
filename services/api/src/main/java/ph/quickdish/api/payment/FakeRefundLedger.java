package ph.quickdish.api.payment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * The refunds the fake gateway has created in this process, keyed by the provider payment id, so its listing can
 * report what it answered earlier. It never leaves the process, it holds no credential and it exists only under the
 * {@code test} or {@code local-e2e} profile and never with {@code prod} or {@code production}.
 *
 * <p>It is a separate class, and the only public thing on it is {@link #complete}, because the deterministic
 * end-to-end run needs one way to drive a waiting fake refund to succeeded, and the keyed local-only endpoint that
 * does it lives in another package.
 */
@Component
@Profile("(test | local-e2e) & !prod & !production")
public final class FakeRefundLedger {

    /** One refund the fake answered with. There is no {@code toString}: it carries the diner's claim link. */
    record Entry(String providerRefundId, UUID refundId, RefundStatus status, long amountCentavos, String claimLink,
            long sequence) {

        Entry succeeded() {
            return new Entry(providerRefundId, refundId, RefundStatus.SUCCEEDED, amountCentavos, claimLink, sequence);
        }
    }

    private final Map<String, List<Entry>> byPayment = new ConcurrentHashMap<>();
    private final Map<String, String> paymentByRefund = new ConcurrentHashMap<>();
    private long sequence;

    /** Remembers what the fake answered, so a later listing of that payment reports it. */
    synchronized void remember(String providerPaymentId, Entry entry) {
        Entry stored = new Entry(entry.providerRefundId(), entry.refundId(), entry.status(), entry.amountCentavos(),
                entry.claimLink(), ++sequence);
        List<Entry> refunds = byPayment.computeIfAbsent(providerPaymentId, key -> new ArrayList<>());
        refunds.removeIf(existing -> existing.providerRefundId().equals(stored.providerRefundId()));
        refunds.add(stored);
        paymentByRefund.put(stored.providerRefundId(), providerPaymentId);
    }

    /** Every refund this process created for one payment, oldest first. */
    synchronized List<Entry> forPayment(String providerPaymentId) {
        List<Entry> refunds = byPayment.getOrDefault(providerPaymentId, List.of());
        return refunds.stream().sorted(Comparator.comparingLong(Entry::sequence)).toList();
    }

    /**
     * Drives a waiting fake refund to succeeded, the way the provider would once the diner has claimed it.
     *
     * @return false when this process never created that refund, or it is already settled
     */
    public synchronized boolean complete(String providerRefundId) {
        String paymentId = providerRefundId == null ? null : paymentByRefund.get(providerRefundId);
        if (paymentId == null) {
            return false;
        }
        List<Entry> refunds = byPayment.getOrDefault(paymentId, List.of());
        for (int index = 0; index < refunds.size(); index++) {
            Entry entry = refunds.get(index);
            if (entry.providerRefundId().equals(providerRefundId) && entry.status() == RefundStatus.PENDING) {
                refunds.set(index, entry.succeeded());
                return true;
            }
        }
        return false;
    }
}
