package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.payment.RefundStore.Backlog;
import ph.quickdish.api.payment.RefundStore.Due;
import ph.quickdish.api.payment.RefundStore.Sibling;

/**
 * Finishes refunds whose answer this product never heard. It is a separate component from
 * {@link PaymentReconciliationJob} because that job's contract is that it leaves notes and never decides, and this
 * one must decide: the provider's answer about a refund is authoritative, and a refund stuck as requested is money a
 * diner is waiting for. PayMongo does not re-send missed events, so this pass is not a nicety; it is the only way
 * the settlements lost in a webhook outage come back.
 *
 * <p>Each pass leases a bounded batch and <strong>commits the lease before any network work</strong>: requested
 * refunds whose next attempt is due, and refunds the provider accepted that have waited past their stale window. For
 * each one it then <strong>lists the payment's refunds</strong> and settles from what the provider actually holds.
 * It never blindly resends: a resend of a request whose first attempt we cannot see is the one thing that could turn
 * a stuck refund into a double refund, so a request is sent again only when the listing shows nothing, with bounded
 * attempts and backoff, and after those are used up the refund is kept as failed with {@code RETRIES_EXHAUSTED}.
 *
 * <p>A listed refund is matched to our row by the refund id we sent as metadata first, then by the provider's own id
 * when we already know it, and only then by amount — and an amount alone decides only when exactly one listed refund
 * of that amount is unaccounted for, because two refunds of one payment for the same amount are otherwise
 * indistinguishable, which is precisely the case where a wrong match would refund twice.
 *
 * <p>A refund is never marked failed on our own clock. Even a claim link whose three days have passed waits for the
 * provider to say so, because only the provider knows whether the diner reached the form in time. The scheduled
 * method never throws, so the timer keeps running, and every terminal row gives up its lease.
 */
@Component
class RefundReconciliationJob {

    private static final Logger LOG = LoggerFactory.getLogger(RefundReconciliationJob.class);
    private static final String RETRIES_EXHAUSTED = "RETRIES_EXHAUSTED";
    private static final String PROVIDER_FAILED = "PROVIDER_FAILED";
    private static final int FAILURE_CODE_MAX = 40;

    /**
     * How many pages of one payment's refunds to follow. The provider's default page size and this product's
     * per-order cap are both ten, so ten pages is far more than a payment can hold and still ends a provider that
     * keeps saying there is more.
     */
    private static final int MAX_PAGES = 10;

    /** How many entries to ask the provider for at a time; stated explicitly, because its own default is smaller. */
    private static final int PAGE_SIZE = 10;

    /** What one pass did. */
    record Summary(int settled, int resent, int failed, int unchanged) {
    }

    private final RefundRepository refunds;
    private final RefundStore store;
    private final PaymentRepository payments;
    private final PaymentGateway gateway;
    private final RefundProperties properties;
    private final QuickDishMetrics metrics;
    private final TransactionTemplate transaction;
    private final Clock clock;

    RefundReconciliationJob(RefundRepository refunds, RefundStore store, PaymentRepository payments,
            PaymentGateway gateway, RefundProperties properties, QuickDishMetrics metrics,
            PlatformTransactionManager transactionManager, Clock clock) {
        this.refunds = refunds;
        this.store = store;
        this.payments = payments;
        this.gateway = gateway;
        this.properties = properties;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** The timer. Never throws, so the timer keeps running. */
    @Scheduled(fixedDelayString = "${quickdish.refund.reconciliation.interval:PT2M}",
            initialDelayString = "${quickdish.refund.reconciliation.initial-delay:PT1M}")
    void run() {
        try {
            reconcile(clock.instant());
        } catch (RuntimeException e) {
            LOG.error("Refund reconciliation failed errorType={}", e.getClass().getSimpleName());
        }
    }

    /** One bounded pass as of {@code now}. */
    Summary reconcile(Instant now) {
        List<Due> leased = lease(now);
        int settled = 0;
        int resent = 0;
        int failed = 0;
        int unchanged = 0;
        for (Due due : leased) {
            Disposition disposition;
            try {
                disposition = reconcile(due, now);
            } catch (RuntimeException e) {
                // One refund's trouble is not the pass's: the lease expires and the next pass tries again.
                LOG.warn("A refund could not be reconciled refundId={} errorType={}", due.refundId(),
                        e.getClass().getSimpleName());
                disposition = Disposition.UNCHANGED;
            }
            switch (disposition) {
                case SETTLED -> settled++;
                case RESENT -> resent++;
                case FAILED -> failed++;
                case UNCHANGED -> unchanged++;
            }
        }
        gauges(now);
        if (settled > 0 || failed > 0) {
            LOG.info("Refunds reconciled settled={} resent={} failed={} unchanged={}", settled, resent, failed,
                    unchanged);
        }
        return new Summary(settled, resent, failed, unchanged);
    }

    /** What one refund's pass did to it. */
    private enum Disposition { SETTLED, RESENT, FAILED, UNCHANGED }

    /** Takes the batch and commits the lease, so the network work below holds no transaction and no row lock. */
    private List<Due> lease(Instant now) {
        Instant leaseUntil = now.plus(properties.lease());
        List<Due> leased = transaction.execute(status -> {
            List<Due> due = store.dueRefunds(now, now.minus(properties.pendingStaleAfter()),
                    now.minus(claimLinkStaleAfter()), properties.reconciliation().batchSize());
            for (Due refund : due) {
                store.lease(refund.tenant(), refund.refundId(), leaseUntil, now);
            }
            return due;
        });
        return leased == null ? List.of() : leased;
    }

    /**
     * A refund carrying a claim link waits four times as long before it is looked at: the diner has three days to
     * claim it, and nothing can be concluded from its silence until those are over.
     */
    private Duration claimLinkStaleAfter() {
        Duration stale = properties.pendingStaleAfter();
        Duration fourDays = Duration.ofDays(4);
        return stale.compareTo(fourDays) > 0 ? stale : fourDays;
    }

    private Disposition reconcile(Due due, Instant now) {
        if (due.providerPaymentId() == null) {
            // Nothing can be asked about a payment the provider never named; it is an operator's case, not ours.
            transaction.executeWithoutResult(status -> release(due, now));
            return Disposition.UNCHANGED;
        }
        Optional<RefundListing.Entry> answer;
        try {
            answer = listing(due);
        } catch (PaymentGatewayException failure) {
            // Quiet: the provider is unreachable or would not answer, and nothing about the refund has changed.
            LOG.warn("The provider could not be read for a refund refundId={} kind={} code={}", due.refundId(),
                    failure.kind(), failure.failureCode());
            transaction.executeWithoutResult(status -> release(due, now));
            return Disposition.UNCHANGED;
        }
        if (answer.isPresent()) {
            ProviderRefund provider = answer.get().refund();
            Boolean applied = transaction.execute(status -> apply(due, provider, now));
            return Boolean.TRUE.equals(applied) ? Disposition.SETTLED : Disposition.UNCHANGED;
        }
        if (due.status() != RefundStatus.REQUESTED) {
            // The provider accepted it and has not finished; only it can say what became of it.
            transaction.executeWithoutResult(status -> release(due, now));
            return Disposition.UNCHANGED;
        }
        if (due.attemptCount() >= properties.maxAttempts()) {
            transaction.executeWithoutResult(status -> fail(due, RETRIES_EXHAUSTED, now));
            metrics.refundFailed(RETRIES_EXHAUSTED);
            metrics.refundSettled(RefundStatus.FAILED.name());
            LOG.error("A refund was given up on after {} attempts refundId={}", due.attemptCount(), due.refundId());
            return Disposition.FAILED;
        }
        return resend(due, now);
    }

    /**
     * The provider's own record of this refund, if it holds one: every page is followed, because the provider's
     * default page size is no larger than this product's per-order refund cap.
     */
    private Optional<RefundListing.Entry> listing(Due due) {
        List<RefundListing.Entry> entries = new ArrayList<>();
        String after = null;
        for (int page = 0; page < MAX_PAGES; page++) {
            RefundListing listed = gateway.listRefunds(new ListRefundsCommand(due.tenant(), due.environment(),
                    due.providerPaymentId(), PAGE_SIZE, after));
            entries.addAll(listed.entries());
            if (!listed.hasMore() || listed.entries().isEmpty()) {
                break;
            }
            after = entries.get(entries.size() - 1).refund().providerRefundId();
        }
        return match(due, entries);
    }

    /** Which listed refund is this row's: our own metadata first, then the provider's id, then an exact amount. */
    private Optional<RefundListing.Entry> match(Due due, List<RefundListing.Entry> entries) {
        for (RefundListing.Entry entry : entries) {
            if (due.refundId().equals(entry.quickdishRefundId())) {
                return Optional.of(entry);
            }
        }
        if (due.providerRefundId() != null) {
            for (RefundListing.Entry entry : entries) {
                if (due.providerRefundId().equals(entry.refund().providerRefundId())) {
                    return Optional.of(entry);
                }
            }
        }
        return byAmountAlone(due, entries);
    }

    /**
     * An amount decides only when exactly one listed refund of that amount belongs to no refund of ours: the
     * provider holds the refunds of every one of this payment's rows, and two of them for the same amount cannot be
     * told apart.
     */
    private Optional<RefundListing.Entry> byAmountAlone(Due due, List<RefundListing.Entry> entries) {
        List<Sibling> siblings = transaction.execute(status -> store.refundsOfPayment(due.tenant(), due.paymentId()));
        Set<String> claimed = new HashSet<>();
        Set<UUID> ours = new HashSet<>();
        for (Sibling sibling : Objects.requireNonNull(siblings, "siblings")) {
            ours.add(sibling.refundId());
            if (sibling.providerRefundId() != null) {
                claimed.add(sibling.providerRefundId());
            }
        }
        RefundListing.Entry candidate = null;
        for (RefundListing.Entry entry : entries) {
            boolean accountedFor = claimed.contains(entry.refund().providerRefundId())
                    || (entry.quickdishRefundId() != null && ours.contains(entry.quickdishRefundId()));
            if (accountedFor || entry.refund().amountCentavos() != due.amountCentavos()) {
                continue;
            }
            if (candidate != null) {
                LOG.warn("Two refunds of one payment could not be told apart refundId={}", due.refundId());
                return Optional.empty();
            }
            candidate = entry;
        }
        return Optional.ofNullable(candidate);
    }

    /** Sends the request again, with the attempt counted and committed before the call. */
    private Disposition resend(Due due, Instant now) {
        Instant nextAttempt = now.plus(properties.backoffAfter(due.attemptCount() + 1));
        transaction.executeWithoutResult(status -> {
            Refund refund = locked(due);
            if (refund.getStatus().isWaiting()) {
                refund.markAttempted(nextAttempt, now);
                refunds.saveAndFlush(refund);
            }
        });
        ProviderRefund answer;
        try {
            answer = gateway.createRefund(new CreateRefundCommand(due.tenant(), due.environment(), due.refundId(),
                    due.providerPaymentId(), due.paymentMethod(), due.amountCentavos(), due.providerReason(),
                    due.orderNumber()));
        } catch (PaymentGatewayException failure) {
            LOG.warn("A refund could not be sent again refundId={} kind={} code={}", due.refundId(), failure.kind(),
                    failure.failureCode());
            if (failure.kind() != PaymentGatewayException.Kind.REJECTED) {
                // Still undecided, and already scheduled: the next pass reads the provider before sending again.
                return Disposition.RESENT;
            }
            String code = shortCode(failure.failureCode());
            transaction.executeWithoutResult(status -> fail(due, code, now));
            metrics.refundFailed(code);
            metrics.refundSettled(RefundStatus.FAILED.name());
            return Disposition.FAILED;
        }
        Boolean applied = transaction.execute(status -> apply(due, answer, now));
        return Boolean.TRUE.equals(applied) ? Disposition.SETTLED : Disposition.RESENT;
    }

    /**
     * Records what the provider holds. The refund row first and then the payment, which is the one global lock
     * order; this path never touches the order.
     *
     * @return true when the row reached a decision here
     */
    private boolean apply(Due due, ProviderRefund answer, Instant now) {
        Refund refund = locked(due);
        if (!refund.getStatus().isWaiting()) {
            // A webhook or the provider's own answer settled it meanwhile; both are authoritative.
            return false;
        }
        lockPayment(due);
        switch (answer.status()) {
            case SUCCEEDED -> {
                refund.markSucceeded(answer.providerRefundId(), answer.claimLink(), now);
                store.settlePending(due.tenant(), due.paymentId(), refund.getAmountCentavos(), now);
                metrics.refundSettled(RefundStatus.SUCCEEDED.name());
            }
            case FAILED -> {
                refund.markFailed(PROVIDER_FAILED, now);
                store.releasePending(due.tenant(), due.paymentId(), refund.getAmountCentavos(), now);
                metrics.refundSettled(RefundStatus.FAILED.name());
                metrics.refundFailed(PROVIDER_FAILED);
            }
            case PENDING -> {
                refund.markPending(answer.providerRefundId(), answer.claimLink(),
                        now.plus(properties.backoffAfter(refund.getAttemptCount() + 1)), now);
                refunds.saveAndFlush(refund);
                return false;
            }
            case REQUESTED -> throw new IllegalStateException("A provider answer is never a request");
        }
        refunds.saveAndFlush(refund);
        return true;
    }

    /** Gives the refund up, with the reason kept as a stable code. */
    private void fail(Due due, String failureCode, Instant now) {
        Refund refund = locked(due);
        if (!refund.getStatus().isWaiting()) {
            return;
        }
        lockPayment(due);
        refund.markFailed(failureCode, now);
        store.releasePending(due.tenant(), due.paymentId(), refund.getAmountCentavos(), now);
        refunds.saveAndFlush(refund);
    }

    /** Lets the refund go until its next attempt is due, with nothing about it changed. */
    private void release(Due due, Instant now) {
        Refund refund = locked(due);
        if (!refund.getStatus().isWaiting()) {
            return;
        }
        refund.releaseLease(now.plus(properties.backoffAfter(refund.getAttemptCount() + 1)), now);
        refunds.saveAndFlush(refund);
    }

    private Refund locked(Due due) {
        return refunds.lockByRestaurantIdAndId(due.tenant().value(), due.refundId())
                .orElseThrow(() -> new IllegalStateException("A refund disappeared from its own restaurant"));
    }

    /** Takes the payment's row lock, which the counter move needs and which comes after the refund's. */
    private void lockPayment(Due due) {
        payments.lockByRestaurantIdAndId(due.tenant().value(), due.paymentId())
                .orElseThrow(() -> new IllegalStateException("The payment a refund belongs to disappeared"));
    }

    private void gauges(Instant now) {
        Backlog backlog = transaction.execute(status ->
                store.backlog(now.minus(properties.pendingStaleAfter())));
        if (backlog == null) {
            return;
        }
        metrics.refundBacklog(backlog.pending(), backlog.stuck(), backlog.failed());
        metrics.refundsOwed(backlog.owed());
        if (backlog.stuck() > 0 || backlog.owed() > 0) {
            LOG.warn("Refunds waiting for attention stuck={} owed={}", backlog.stuck(), backlog.owed());
        }
    }

    private static String shortCode(String failureCode) {
        return failureCode == null || failureCode.length() <= FAILURE_CODE_MAX ? failureCode
                : failureCode.substring(0, FAILURE_CODE_MAX);
    }
}
