package ph.quickdish.api.receipt;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One recorded print of a receipt. BIR practice distinguishes the original from a reprint, so the trail is kept and
 * the mark is derived from it rather than from a counter on the immutable receipt row.
 *
 * <p>The staff display name is denormalized here because it is the one render input of a receipt that is genuinely
 * mutable: a reprint has to state who made the original even after that person is renamed or removed.
 */
@Entity
@Table(name = "receipt_prints")
class ReceiptPrint implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "receipt_id", nullable = false, updatable = false)
    private UUID receiptId;

    @Column(name = "printed_by", updatable = false)
    private UUID printedBy;

    @Column(name = "printed_by_name", updatable = false, length = 120)
    private String printedByName;

    @Column(name = "reprint", nullable = false, updatable = false)
    private boolean reprint;

    @Column(name = "printed_at", nullable = false, updatable = false)
    private Instant printedAt;

    protected ReceiptPrint() {
    }

    /**
     * @param printedBy the staff member who printed, or null for a diner's own print
     * @param reprint true when a print of this receipt had already been recorded
     */
    static ReceiptPrint record(TenantId tenant, UUID receiptId, UUID printedBy, String printedByName,
            boolean reprint, Instant printedAt) {
        ReceiptPrint print = new ReceiptPrint();
        print.id = UUID.randomUUID();
        print.restaurantId = tenant.value();
        print.receiptId = receiptId;
        print.printedBy = printedBy;
        print.printedByName = printedByName;
        print.reprint = reprint;
        print.printedAt = printedAt;
        return print;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    String getPrintedByName() {
        return printedByName;
    }

    boolean isReprint() {
        return reprint;
    }

    Instant getPrintedAt() {
        return printedAt;
    }
}
