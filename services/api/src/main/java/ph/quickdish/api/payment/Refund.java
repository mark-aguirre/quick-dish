package ph.quickdish.api.payment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.shift.ShiftRef;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * One refund of one payment. The row exists before the provider is ever called, so an answer this product never
 * hears is recoverable; its money, actor and reason can never change and its status only moves forward, which the
 * database enforces with a guard trigger rather than trusting this class.
 *
 * <p>There is no {@code toString}: the row holds the claim link a diner claims their money with, which is a bearer
 * capability and never belongs in a log line.
 */
@Entity
@Table(name = "order_refunds")
class Refund implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    /**
     * The order this refund belongs to. It is null for a share refund that moved money only, and set for a share
     * refund of named lines as well as the share, because the refund lines key on the round the units leave.
     */
    @Column(name = "order_id", updatable = false)
    private UUID orderId;

    /** The share of a tab whose payment this refund returns, or null when the subject is an order. */
    @Column(name = "tab_share_id", updatable = false)
    private UUID tabShareId;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private UUID paymentId;

    /** The post-refund calculation of the order, written in the same transaction as this row. */
    @Column(name = "resulting_snapshot_id", nullable = false, updatable = false)
    private UUID resultingSnapshotId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private RefundMode kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private RefundStatus status;

    @Column(name = "amount_centavos", nullable = false, updatable = false)
    private long amountCentavos;

    @Column(name = "gross_centavos", nullable = false, updatable = false)
    private long grossCentavos;

    @Column(name = "merchant_discount_centavos", nullable = false, updatable = false)
    private long merchantDiscountCentavos;

    @Column(name = "vat_exempt_centavos", nullable = false, updatable = false)
    private long vatExemptCentavos;

    @Column(name = "statutory_discount_centavos", nullable = false, updatable = false)
    private long statutoryDiscountCentavos;

    /**
     * The part of the amount that is service charge going back. It is the fourth term of the row's own identity:
     * {@code amount = gross - merchantDiscount - vatExempt - statutoryDiscount + serviceCharge}.
     */
    @Column(name = "service_charge_centavos", nullable = false, updatable = false)
    private long serviceChargeCentavos;

    @Column(nullable = false, updatable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", nullable = false, updatable = false, length = 30)
    private OrderActionReason reasonCode;

    @Column(name = "actor_id", nullable = false, updatable = false)
    private UUID actorId;

    @Column(name = "client_request_id", nullable = false, updatable = false)
    private UUID clientRequestId;

    @Column(nullable = false, updatable = false, length = 20)
    private String provider;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 4)
    private PaymentEnvironment environment;

    @Column(name = "provider_refund_id", length = 120)
    private String providerRefundId;

    @Column(name = "provider_reason", nullable = false, updatable = false, length = 30)
    private String providerReason;

    /** The diner's claim ticket on one rail. Written once, when it becomes known, and never logged. */
    @Column(name = "provider_transfer_link", length = 512)
    private String providerTransferLink;

    @Column(name = "failure_code", length = 40)
    private String failureCode;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "settled_at")
    private Instant settledAt;

    /**
     * The drawer this refund's cash left, or null for a refund that went back through a payment provider and so
     * passed through no drawer at all. A cash refund always names one: the record type that writes it takes the
     * open shift, so cash handed back with no drawer behind it cannot be expressed.
     */
    @Column(name = "shift_id", updatable = false)
    private UUID shiftId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Refund() {
    }

    /**
     * A refund committed before the provider is called: it is requested, it holds a lease for whoever is acting on
     * it, and its first attempt time is set rather than left null, because the safety net's query compares that
     * column with now and a null would make the row it exists for invisible for ever.
     */
    static Refund requested(TenantId tenant, UUID orderId, UUID paymentId, UUID resultingSnapshotId, RefundMode kind,
            long amountCentavos, long grossCentavos, long merchantDiscountCentavos, long vatExemptCentavos,
            long statutoryDiscountCentavos, long serviceChargeCentavos, String currency,
            OrderActionReason reasonCode, UUID actorId,
            UUID clientRequestId, String provider, PaymentEnvironment environment, String providerReason,
            Instant now, Instant leaseUntil, Instant nextAttemptAt) {
        Refund refund = base(tenant, orderId, paymentId, resultingSnapshotId, kind, amountCentavos, grossCentavos,
                merchantDiscountCentavos, vatExemptCentavos, statutoryDiscountCentavos, serviceChargeCentavos,
                currency, reasonCode,
                actorId, clientRequestId, provider, environment, providerReason, now);
        refund.status = RefundStatus.REQUESTED;
        refund.leaseExpiresAt = leaseUntil;
        refund.nextAttemptAt = nextAttemptAt;
        return refund;
    }

    /**
     * A refund of nothing, which is a void: units left the ticket that cost the diner nothing. The provider is
     * never called, so the row is settled on the spot and can carry no provider id and no lease.
     */
    static Refund settledVoid(TenantId tenant, UUID orderId, UUID paymentId, UUID resultingSnapshotId, RefundMode kind,
            long grossCentavos, long merchantDiscountCentavos, long vatExemptCentavos,
            long statutoryDiscountCentavos, long serviceChargeCentavos, String currency,
            OrderActionReason reasonCode, UUID actorId,
            UUID clientRequestId, String provider, PaymentEnvironment environment, String providerReason,
            Instant now) {
        Refund refund = base(tenant, orderId, paymentId, resultingSnapshotId, kind, 0, grossCentavos,
                merchantDiscountCentavos, vatExemptCentavos, statutoryDiscountCentavos, serviceChargeCentavos,
                currency, reasonCode,
                actorId, clientRequestId, provider, environment, providerReason, now);
        refund.status = RefundStatus.SUCCEEDED;
        refund.settledAt = now;
        return refund;
    }

    /**
     * A refund of one share of a tab, committed before the provider is called. The subject is the share, whose
     * payment is what is being returned; a share refund of named lines also records the round those units leave,
     * because order_refund_lines keys on that round and a line refund is only ever offered when the units belong
     * to one payer. For a refund of money alone the round is null: the money was paid against the bill.
     */
    static Refund requestedForShare(TenantId tenant, UUID shareId, UUID roundId, UUID paymentId,
            UUID resultingSnapshotId, RefundMode kind, long amountCentavos, long grossCentavos, long merchantDiscountCentavos,
            long vatExemptCentavos, long statutoryDiscountCentavos, long serviceChargeCentavos, String currency,
            OrderActionReason reasonCode, UUID actorId, UUID clientRequestId, String provider,
            PaymentEnvironment environment, String providerReason, Instant now, Instant leaseUntil,
            Instant nextAttemptAt) {
        Refund refund = requested(tenant, roundId, paymentId, resultingSnapshotId, kind, amountCentavos,
                grossCentavos, merchantDiscountCentavos, vatExemptCentavos, statutoryDiscountCentavos,
                serviceChargeCentavos, currency, reasonCode, actorId, clientRequestId, provider, environment,
                providerReason, now, leaseUntil, nextAttemptAt);
        refund.tabShareId = Objects.requireNonNull(shareId, "shareId");
        return refund;
    }

    /**
     * Cash handed back out of the drawer. The money leaves inside the request, so the row is written
     * {@code SUCCEEDED} with its settlement time already on it: a {@code REQUESTED} row would be a lie the
     * reconciliation pass would then chase for ever, and the unsettled-refund index is partial on the waiting
     * states, so that pass never sees this row at all. It carries no provider refund id, no claim link and no
     * lease, which the database also checks.
     */
    static Refund settledCash(TenantId tenant, UUID orderId, UUID paymentId, UUID resultingSnapshotId,
            RefundMode kind, long amountCentavos, long grossCentavos, long merchantDiscountCentavos,
            long vatExemptCentavos, long statutoryDiscountCentavos, long serviceChargeCentavos, String currency,
            OrderActionReason reasonCode, UUID actorId, UUID clientRequestId, String provider,
            PaymentEnvironment environment, String providerReason, ShiftRef shift, Instant now) {
        Refund refund = base(tenant, orderId, paymentId, resultingSnapshotId, kind, amountCentavos, grossCentavos,
                merchantDiscountCentavos, vatExemptCentavos, statutoryDiscountCentavos, serviceChargeCentavos,
                currency, reasonCode, actorId, clientRequestId, provider, environment, providerReason, now);
        refund.status = RefundStatus.SUCCEEDED;
        refund.settledAt = now;
        refund.shiftId = Objects.requireNonNull(shift, "shift").shiftId();
        return refund;
    }

    /** The same drawer refund against one share of a tab. */
    static Refund settledCashForShare(TenantId tenant, UUID shareId, UUID roundId, UUID paymentId,
            UUID resultingSnapshotId, RefundMode kind, long amountCentavos, long grossCentavos,
            long merchantDiscountCentavos, long vatExemptCentavos, long statutoryDiscountCentavos,
            long serviceChargeCentavos, String currency, OrderActionReason reasonCode, UUID actorId,
            UUID clientRequestId, String provider, PaymentEnvironment environment, String providerReason,
            ShiftRef shift, Instant now) {
        Refund refund = settledCash(tenant, roundId, paymentId, resultingSnapshotId, kind, amountCentavos,
                grossCentavos, merchantDiscountCentavos, vatExemptCentavos, statutoryDiscountCentavos,
                serviceChargeCentavos, currency, reasonCode, actorId, clientRequestId, provider, environment,
                providerReason, shift, now);
        refund.tabShareId = Objects.requireNonNull(shareId, "shareId");
        return refund;
    }

    /** A share refund of nothing, which is a void: it is settled on the spot and never reaches the provider. */
    static Refund settledVoidForShare(TenantId tenant, UUID shareId, UUID roundId, UUID paymentId,
            UUID resultingSnapshotId, RefundMode kind, long grossCentavos, long merchantDiscountCentavos, long vatExemptCentavos,
            long statutoryDiscountCentavos, long serviceChargeCentavos, String currency,
            OrderActionReason reasonCode, UUID actorId, UUID clientRequestId, String provider,
            PaymentEnvironment environment, String providerReason, Instant now) {
        Refund refund = settledVoid(tenant, roundId, paymentId, resultingSnapshotId, kind, grossCentavos,
                merchantDiscountCentavos, vatExemptCentavos, statutoryDiscountCentavos, serviceChargeCentavos,
                currency, reasonCode, actorId, clientRequestId, provider, environment, providerReason, now);
        refund.tabShareId = Objects.requireNonNull(shareId, "shareId");
        return refund;
    }

    private static Refund base(TenantId tenant, UUID orderId, UUID paymentId, UUID resultingSnapshotId,
            RefundMode kind, long amountCentavos, long grossCentavos, long merchantDiscountCentavos,
            long vatExemptCentavos, long statutoryDiscountCentavos, long serviceChargeCentavos,
            String currency, OrderActionReason reasonCode,
            UUID actorId, UUID clientRequestId, String provider, PaymentEnvironment environment,
            String providerReason, Instant now) {
        Refund refund = new Refund();
        refund.id = UUID.randomUUID();
        refund.restaurantId = tenant.value();
        refund.orderId = orderId;
        refund.paymentId = paymentId;
        refund.resultingSnapshotId = resultingSnapshotId;
        refund.kind = kind;
        refund.amountCentavos = amountCentavos;
        refund.grossCentavos = grossCentavos;
        refund.merchantDiscountCentavos = merchantDiscountCentavos;
        refund.vatExemptCentavos = vatExemptCentavos;
        refund.statutoryDiscountCentavos = statutoryDiscountCentavos;
        refund.serviceChargeCentavos = serviceChargeCentavos;
        refund.currency = currency;
        refund.reasonCode = reasonCode;
        refund.actorId = actorId;
        refund.clientRequestId = clientRequestId;
        refund.provider = provider;
        refund.environment = environment;
        refund.providerReason = providerReason;
        refund.attemptCount = 0;
        refund.requestedAt = now;
        refund.createdAt = now;
        refund.updatedAt = now;
        return refund;
    }

    /** The provider sent the money: terminal, so the lease and the next attempt are both given up. */
    void markSucceeded(String providerRefundId, String claimLink, Instant now) {
        requireWaiting();
        this.status = RefundStatus.SUCCEEDED;
        rememberProvider(providerRefundId, claimLink);
        this.settledAt = now;
        this.leaseExpiresAt = null;
        this.nextAttemptAt = null;
        this.updatedAt = now;
    }

    /**
     * The provider accepted it and is working on it. The money stays counted as pending, the lease is given up so
     * nothing holds the row, and the safety net is told when it may read the provider again.
     */
    void markPending(String providerRefundId, String claimLink, Instant nextAttemptAt, Instant now) {
        requireWaiting();
        this.status = RefundStatus.PENDING;
        rememberProvider(providerRefundId, claimLink);
        this.leaseExpiresAt = null;
        this.nextAttemptAt = nextAttemptAt;
        this.updatedAt = now;
    }

    /**
     * One more request was sent to the provider and no decision was heard. The attempt is counted, the row keeps
     * its status, the lease is given up and the next attempt is scheduled; the safety net stops sending once the
     * attempts are used up.
     */
    void markAttempted(Instant nextAttemptAt, Instant now) {
        requireWaiting();
        this.attemptCount++;
        this.leaseExpiresAt = null;
        this.nextAttemptAt = nextAttemptAt;
        this.updatedAt = now;
    }

    /**
     * The provider was read and said nothing new, so the row is left exactly as it is for the next pass. No attempt
     * is counted: a listing is a read, and only a request that moves money is an attempt.
     */
    void releaseLease(Instant nextAttemptAt, Instant now) {
        requireWaiting();
        this.leaseExpiresAt = null;
        this.nextAttemptAt = nextAttemptAt;
        this.updatedAt = now;
    }

    /** The provider refused it, or it was given up on: terminal, with the reason kept as a stable code. */
    void markFailed(String failureCode, Instant now) {
        requireWaiting();
        this.status = RefundStatus.FAILED;
        this.failureCode = failureCode;
        this.settledAt = now;
        this.leaseExpiresAt = null;
        this.nextAttemptAt = null;
        this.updatedAt = now;
    }

    private void rememberProvider(String providerRefundId, String claimLink) {
        // Each is written once, when it becomes known; the guard trigger refuses any later change to either.
        if (this.providerRefundId == null) {
            this.providerRefundId = providerRefundId;
        }
        if (this.providerTransferLink == null) {
            this.providerTransferLink = claimLink;
        }
    }

    private void requireWaiting() {
        if (!status.isWaiting()) {
            throw new IllegalStateException("Refund is %s, which is terminal".formatted(status));
        }
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getOrderId() {
        return orderId;
    }

    UUID getPaymentId() {
        return paymentId;
    }

    RefundMode getKind() {
        return kind;
    }

    RefundStatus getStatus() {
        return status;
    }

    long getAmountCentavos() {
        return amountCentavos;
    }

    int getAttemptCount() {
        return attemptCount;
    }

    String getProviderRefundId() {
        return providerRefundId;
    }

    String getProviderTransferLink() {
        return providerTransferLink;
    }

    String getFailureCode() {
        return failureCode;
    }

    Instant getSettledAt() {
        return settledAt;
    }
}
