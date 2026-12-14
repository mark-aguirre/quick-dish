package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.payment.PaymentSettlement.Outcome;
import ph.quickdish.api.payment.WebhookInboxStore.InboxEvent;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Decides what a stored, verified refund event does, and does it, beside the untouched {@link PaymentSettlement}.
 * The caller ({@link PaymentWebhookWorker}) runs this in one transaction that also holds the inbox row's lock, so
 * the refund reaching its terminal state, the payment's counters moving with it and the inbox row's outcome commit
 * together or not at all.
 *
 * <p>It takes the refund row's lock and then the payment's, in that order and never the order's, which is the one
 * global lock order this product keeps: a webhook settling a refund and a staff member creating one can therefore
 * never deadlock.
 *
 * <p>A refund this product never created is a refund made in the provider's own dashboard. No refund row is
 * invented for it — it would have no actor and no reason — and the counters cannot move with it either, because
 * they are a function of this product's own refunds and the deferred trigger proves them. The payment is noted
 * instead, which closes it to further refunds here, and that is deliberately a <em>processed</em> outcome: asking
 * again can never change the answer, and a growing failed backlog about dashboard refunds would hide the events
 * that matter.
 *
 * <p>A returned {@link Outcome} is final (the worker stores it); an exception means "try again".
 */
@Component
class RefundSettlement {

    private static final Logger LOG = LoggerFactory.getLogger(RefundSettlement.class);
    private static final String PROVIDER_FAILED = "PROVIDER_FAILED";

    private final RefundRepository refunds;
    private final PaymentRepository payments;
    private final RefundStore store;
    private final PaymentProperties paymentProperties;
    private final RefundProperties properties;
    private final QuickDishMetrics metrics;
    private final Clock clock;

    RefundSettlement(RefundRepository refunds, PaymentRepository payments, RefundStore store,
            PaymentProperties paymentProperties, RefundProperties properties, QuickDishMetrics metrics,
            Clock clock) {
        this.refunds = refunds;
        this.payments = payments;
        this.store = store;
        this.paymentProperties = paymentProperties;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
    }

    /** Must be called inside a transaction. */
    Outcome settle(InboxEvent event) {
        if (event.providerRefundId() == null || event.refundStatus() == null
                || event.refundAmountCentavos() == null) {
            return Outcome.failed("MALFORMED_EVENT");
        }
        RefundStatus decided = ProviderRefund.statusOf(event.refundStatus());
        if (decided == null) {
            return Outcome.failed("MALFORMED_EVENT");
        }
        TenantId tenant = new TenantId(event.restaurantId());
        // The refund row first, then the payment: the one global lock order, and this path never takes the order's.
        Refund refund = refunds.lockByRestaurantIdAndProviderRefundId(event.restaurantId(), event.providerRefundId())
                .orElse(null);
        Payment payment = payments.lockByRestaurantIdAndId(event.restaurantId(), event.paymentId()).orElse(null);
        if (payment == null) {
            return Outcome.failed("PAYMENT_NOT_FOUND");
        }
        // A row stored before the deployment switched between TEST and LIVE must not move money now.
        PaymentEnvironment active = paymentProperties.environment();
        if (payment.getEnvironment() != active || event.environment() != active) {
            return Outcome.failed("ENVIRONMENT_NOT_ACTIVE");
        }
        Instant now = clock.instant();
        if (refund == null) {
            store.noteExternalRefund(tenant, payment.getId(), RefundService.EXTERNAL_REFUND, now);
            LOG.warn("A refund this product did not create was reported providerPaymentId={}",
                    ProviderIds.mask(payment.getProviderPaymentId()));
            metrics.refundFailed(RefundService.EXTERNAL_REFUND);
            return Outcome.processed("REFUND_UNTRACKED");
        }
        if (!refund.getPaymentId().equals(payment.getId())) {
            return Outcome.failed("REFUND_PAYMENT_MISMATCH");
        }
        if (event.refundAmountCentavos() != refund.getAmountCentavos()) {
            return Outcome.failed("REFUND_AMOUNT_MISMATCH");
        }
        if (!refund.getStatus().isWaiting()) {
            // Already settled by the provider's own answer or by the safety net; both are authoritative.
            return Outcome.processed("REFUND_ALREADY_SETTLED");
        }
        return switch (decided) {
            case SUCCEEDED -> {
                refund.markSucceeded(event.providerRefundId(), null, now);
                store.settlePending(tenant, refund.getPaymentId(), refund.getAmountCentavos(), now);
                refunds.saveAndFlush(refund);
                metrics.refundSettled(RefundStatus.SUCCEEDED.name());
                yield Outcome.processed("REFUND_SUCCEEDED");
            }
            case FAILED -> {
                refund.markFailed(PROVIDER_FAILED, now);
                store.releasePending(tenant, refund.getPaymentId(), refund.getAmountCentavos(), now);
                refunds.saveAndFlush(refund);
                metrics.refundSettled(RefundStatus.FAILED.name());
                metrics.refundFailed(PROVIDER_FAILED);
                yield Outcome.processed("REFUND_FAILED");
            }
            case PENDING -> {
                // Both of the provider's waiting values land here: the money is on its way and nothing is due yet.
                if (refund.getStatus() == RefundStatus.REQUESTED) {
                    refund.markPending(event.providerRefundId(), null,
                            now.plus(properties.initialBackoff()), now);
                    refunds.saveAndFlush(refund);
                }
                yield Outcome.processed("REFUND_STILL_PENDING");
            }
            case REQUESTED -> throw new IllegalStateException("A provider answer is never a request");
        };
    }
}
