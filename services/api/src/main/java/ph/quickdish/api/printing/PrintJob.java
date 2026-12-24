package ph.quickdish.api.printing;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One attempt to produce one document on a register's printer.
 *
 * <p>It does not replace the receipt print trail. A receipt's print is still recorded before anything is sent, so
 * an unrecorded print never happened; this is the record of the attempt beside it, and it is the fact the product
 * could not state before — a receipt that never left the printer used to look exactly like one nobody asked for.
 */
@Entity
@Table(name = "print_jobs")
class PrintJob implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "register_id", nullable = false, updatable = false)
    private UUID registerId;

    @Column(name = "receipt_id", updatable = false)
    private UUID receiptId;

    @Column(name = "order_id", updatable = false)
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, updatable = false)
    private PrintJobKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private PrintJobState state;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "last_error_code", length = 40)
    private String lastErrorCode;

    @Column(name = "requested_by", nullable = false, updatable = false)
    private UUID requestedBy;

    @Column(name = "client_request_id", nullable = false, updatable = false)
    private UUID clientRequestId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected PrintJob() {
    }

    /** A receipt to print. The receipt is the document, so the job cannot exist without one. */
    static PrintJob forReceipt(TenantId tenant, UUID registerId, UUID receiptId, UUID requestedBy,
            UUID clientRequestId, Instant now) {
        PrintJob job = base(tenant, registerId, PrintJobKind.RECEIPT, requestedBy, clientRequestId, now);
        job.receiptId = receiptId;
        return job;
    }

    /** A kitchen ticket to print, for the order whose work it describes. */
    static PrintJob forOrder(TenantId tenant, UUID registerId, UUID orderId, UUID requestedBy,
            UUID clientRequestId, Instant now) {
        PrintJob job = base(tenant, registerId, PrintJobKind.KITCHEN_TICKET, requestedBy, clientRequestId, now);
        job.orderId = orderId;
        return job;
    }

    private static PrintJob base(TenantId tenant, UUID registerId, PrintJobKind kind, UUID requestedBy,
            UUID clientRequestId, Instant now) {
        PrintJob job = new PrintJob();
        job.id = UUID.randomUUID();
        job.restaurantId = tenant.value();
        job.registerId = registerId;
        job.kind = kind;
        job.state = PrintJobState.QUEUED;
        job.attempts = 0;
        job.requestedBy = requestedBy;
        job.clientRequestId = clientRequestId;
        job.createdAt = now;
        job.updatedAt = now;
        return job;
    }

    /**
     * Records what the printer did. Only a failure carries a code, and every failure carries one, which the
     * database checks again.
     */
    void settle(PrintJobState state, String errorCode, Instant now) {
        this.state = state;
        this.lastErrorCode = state == PrintJobState.FAILED ? errorCode : null;
        this.attempts = this.attempts + 1;
        this.updatedAt = now;
    }

    /** Puts a failed or offline job back in the queue. It produces no new document and no new number. */
    void requeue(Instant now) {
        this.state = PrintJobState.QUEUED;
        this.lastErrorCode = null;
        this.updatedAt = now;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getRegisterId() {
        return registerId;
    }

    UUID getReceiptId() {
        return receiptId;
    }

    UUID getOrderId() {
        return orderId;
    }

    PrintJobKind getKind() {
        return kind;
    }

    PrintJobState getState() {
        return state;
    }

    int getAttempts() {
        return attempts;
    }

    String getLastErrorCode() {
        return lastErrorCode;
    }

    UUID getRequestedBy() {
        return requestedBy;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    Instant getUpdatedAt() {
        return updatedAt;
    }
}
