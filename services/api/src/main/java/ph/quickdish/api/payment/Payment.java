package ph.quickdish.api.payment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * The payment of one order through a hosted checkout. It is inserted {@link PaymentStatus#CREATING} before the
 * provider is called (see {@link PaymentStore}), and holds the provider's session once there is one. State changes go
 * through the methods below, which the store calls while it holds the row's lock; there is no {@code toString}, so a
 * log statement can never print the checkout URL.
 */
@Entity
@Table(name = "payments")
class Payment implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    /** The order this payment is for, or null when the money was paid against a share of a tab. */
    @Column(name = "order_id", updatable = false)
    private UUID orderId;

    /**
     * The tab and the share this payment is for, or null when it is for an order. Exactly one subject is always
     * named, which the database checks, and that is the one new fact every money reader depends on: null
     * {@code order_id} is the honest statement that this money was paid against a bill rather than against one
     * order, so no reader can attribute a share of PHP 420 to a round of PHP 1,200.
     */
    @Column(name = "tab_id", updatable = false)
    private UUID tabId;

    @Column(name = "tab_share_id", updatable = false)
    private UUID tabShareId;

    @Column(name = "calculation_snapshot_id", updatable = false)
    private UUID calculationSnapshotId;

    @Column(nullable = false)
    private String provider;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 4)
    private PaymentEnvironment environment;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PaymentStatus status;

    @Column(name = "amount_centavos", nullable = false, updatable = false)
    private long amountCentavos;

    @Column(nullable = false, updatable = false)
    private String currency;

    @Column(name = "provider_session_id")
    private String providerSessionId;

    @Column(name = "checkout_url")
    private String checkoutUrl;

    @Column(name = "checkout_expires_at")
    private Instant checkoutExpiresAt;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(name = "last_failure_code")
    private String lastFailureCode;

    @Column(name = "last_failure_at")
    private Instant lastFailureAt;

    @Column(name = "provider_payment_id")
    private String providerPaymentId;

    @Column(name = "payment_method")
    private String paymentMethod;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "reconciliation_code")
    private String reconciliationCode;

    @Column(name = "reconciled_at")
    private Instant reconciledAt;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Payment() {
    }

    /** True while another caller's reservation is still running at {@code now}. */
    boolean isLeased(Instant now) {
        return leaseExpiresAt != null && leaseExpiresAt.isAfter(now);
    }

    /** Reserves the payment for one provider call; the provider and environment are those of this attempt. */
    void reserve(String provider, PaymentEnvironment environment, Instant now, Instant leaseUntil) {
        requireStatus(PaymentStatus.CREATING);
        this.provider = provider;
        this.environment = environment;
        this.attemptCount++;
        this.leaseExpiresAt = leaseUntil;
        this.updatedAt = now;
    }

    /** Records the provider's session: the payment now waits for the customer. */
    void markPending(HostedCheckoutSession session, Instant now) {
        requireStatus(PaymentStatus.CREATING);
        if (!provider.equals(session.provider())) {
            throw new IllegalStateException("The session was created by a different provider than the payment's");
        }
        this.providerSessionId = session.providerSessionId();
        this.checkoutUrl = session.checkoutUrl();
        this.checkoutExpiresAt = session.expiresAt();
        this.status = PaymentStatus.PENDING;
        this.leaseExpiresAt = null;
        this.lastFailureCode = null;
        this.lastFailureAt = null;
        this.reconciliationCode = null;
        this.reconciledAt = null;
        this.updatedAt = now;
    }

    /**
     * The provider confirmed (by a verified webhook) that this payment was paid. Only a payment that is waiting for
     * the customer can become paid; any note from the reconciliation job is cleared, because the wait is over.
     *
     * @param providerPaymentId PayMongo's payment id ({@code pay_...}), or null when the event carried none
     * @param paymentMethod the allowlisted provider source type, or null when unavailable
     */
    void markPaid(String providerPaymentId, String paymentMethod, Instant now) {
        requireStatus(PaymentStatus.PENDING);
        this.status = PaymentStatus.PAID;
        this.paidAt = now;
        this.providerPaymentId = providerPaymentId;
        this.paymentMethod = paymentMethod;
        this.leaseExpiresAt = null;
        this.lastFailureCode = null;
        this.lastFailureAt = null;
        this.reconciliationCode = null;
        this.reconciledAt = null;
        this.updatedAt = now;
    }

    /**
     * The checkout was closed unpaid: the provider confirmed its session can no longer be paid, or there never was
     * one. Only a payment that is still being prepared or waiting for the customer can expire, so an already paid
     * or closed payment is never touched. Any note from the reconciliation job is kept as the trail of the wait.
     */
    void markExpired(Instant now) {
        if (status != PaymentStatus.CREATING && status != PaymentStatus.PENDING) {
            throw new IllegalStateException("Payment is %s, expected CREATING or PENDING".formatted(status));
        }
        this.status = PaymentStatus.EXPIRED;
        this.leaseExpiresAt = null;
        this.updatedAt = now;
    }

    /** Ends a failed attempt: the reservation is released at once so a retry need not wait for the lease. */
    void releaseAfterFailure(String failureCode, Instant now) {
        requireStatus(PaymentStatus.CREATING);
        this.leaseExpiresAt = null;
        this.lastFailureCode = failureCode;
        this.lastFailureAt = now;
        this.updatedAt = now;
    }

    /** The session this payment holds; only valid when it has one. */
    HostedCheckoutSession session() {
        return new HostedCheckoutSession(providerSessionId, checkoutUrl, checkoutExpiresAt, provider);
    }

    private void requireStatus(PaymentStatus expected) {
        if (status != expected) {
            throw new IllegalStateException("Payment is %s, expected %s".formatted(status, expected));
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

    /** The share of a tab this payment is for, or null when its subject is an order. */
    UUID getTabShareId() {
        return tabShareId;
    }

    /** The tab this payment is for, or null when its subject is an order. */
    UUID getTabId() {
        return tabId;
    }

    UUID getCalculationSnapshotId() {
        return calculationSnapshotId;
    }

    PaymentStatus getStatus() {
        return status;
    }

    int getAttemptCount() {
        return attemptCount;
    }

    String getProviderSessionId() {
        return providerSessionId;
    }

    String getProvider() {
        return provider;
    }

    PaymentEnvironment getEnvironment() {
        return environment;
    }

    long getAmountCentavos() {
        return amountCentavos;
    }

    String getCurrency() {
        return currency;
    }

    /** The provider's own payment id, which a refund is addressed to, or null when the event carried none. */
    String getProviderPaymentId() {
        return providerPaymentId;
    }

    /** The allowlisted provider source type, or null when the provider never reported one. */
    String getPaymentMethod() {
        return paymentMethod;
    }

    Instant getPaidAt() {
        return paidAt;
    }

    /** The reconciliation note, which also records a refund made outside this product. */
    String getReconciliationCode() {
        return reconciliationCode;
    }
}
