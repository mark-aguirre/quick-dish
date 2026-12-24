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

/**
 * What one bill owes and what has been tendered against it. The bill is an order or a tab share, and exactly one of
 * the two is named, which the database states as a biconditional so neither "both" nor "neither" is storable.
 *
 * <p>This row is the arithmetic authority for mixed tender. {@code amountDueCentavos} is frozen when the subject is
 * created, for the same reason a receipt freezes its figures: re-deriving it from a menu that moved would let a
 * bill change after a diner has paid half of it. {@code settledCentavos} may never exceed it, which a CHECK makes
 * unrepresentable rather than merely refused, and the row lock is what makes two concurrent partial tenders
 * serialise on the bill instead of racing a count of payment rows.
 */
@Entity
@Table(name = "subject_settlements")
class SubjectSettlement implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "order_id", updatable = false)
    private UUID orderId;

    @Column(name = "tab_share_id", updatable = false)
    private UUID tabShareId;

    @Column(name = "amount_due_centavos", nullable = false, updatable = false)
    private long amountDueCentavos;

    @Column(name = "settled_centavos", nullable = false)
    private long settledCentavos;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private SettlementStatus status;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected SubjectSettlement() {
    }

    /**
     * The settlement of one order, with nothing tendered yet. A bill that owes nothing is created already settled,
     * because a subject whose amount due is zero is released with no payment at all.
     */
    static SubjectSettlement forOrder(TenantId tenant, UUID orderId, long amountDueCentavos, Instant now) {
        SubjectSettlement settlement = base(tenant, amountDueCentavos, now);
        settlement.orderId = orderId;
        return settlement;
    }

    /** The settlement of one tab share, frozen by the split plan that created it. */
    static SubjectSettlement forShare(TenantId tenant, UUID tabShareId, long amountDueCentavos, Instant now) {
        SubjectSettlement settlement = base(tenant, amountDueCentavos, now);
        settlement.tabShareId = tabShareId;
        return settlement;
    }

    private static SubjectSettlement base(TenantId tenant, long amountDueCentavos, Instant now) {
        SubjectSettlement settlement = new SubjectSettlement();
        settlement.id = UUID.randomUUID();
        settlement.restaurantId = tenant.value();
        settlement.amountDueCentavos = amountDueCentavos;
        settlement.settledCentavos = 0;
        settlement.status = amountDueCentavos == 0 ? SettlementStatus.SETTLED : SettlementStatus.OPEN;
        settlement.createdAt = now;
        settlement.updatedAt = now;
        return settlement;
    }

    /**
     * Adds one tender to the bill. The caller has already refused an amount above the balance; this keeps the
     * status and the figure in step, which the database then checks again.
     */
    void allocate(long amountCentavos, Instant now) {
        this.settledCentavos += amountCentavos;
        this.status = this.settledCentavos == this.amountDueCentavos
                ? SettlementStatus.SETTLED
                : SettlementStatus.OPEN;
        this.updatedAt = now;
    }

    /** What the bill still owes. Never negative: the CHECK on the stored figures makes it impossible. */
    long remainingCentavos() {
        return amountDueCentavos - settledCentavos;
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

    UUID getTabShareId() {
        return tabShareId;
    }

    long getAmountDueCentavos() {
        return amountDueCentavos;
    }

    long getSettledCentavos() {
        return settledCentavos;
    }

    SettlementStatus getStatus() {
        return status;
    }
}
