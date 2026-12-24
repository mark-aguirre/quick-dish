package ph.quickdish.api.ordering;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * A cart a member of staff parked rather than placed. It is not an order: it reserves no stock, holds no
 * promotion, charges nobody and appears on no kitchen board, which is why it carries no amount of any kind. The
 * lines are re-priced by the ordinary create path when the cart is recalled and placed.
 *
 * <p>{@code payload} is the staff order request's own items and bundles as JSON, so a recalled cart goes back
 * through {@link StaffOrderEntryService#create} with no pricing code of its own. A statutory claim is named by id
 * only: the claim's evidence stays in its own table under the custody rules that govern it.
 */
@Entity
@Table(name = "held_carts")
class HeldCart implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(length = 60)
    private String label;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private HeldCartState state;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, updatable = false)
    private OrderChannel channel;

    @Column(name = "table_id", updatable = false)
    private UUID tableId;

    @Column(name = "table_label", length = 40, updatable = false)
    private String tableLabel;

    @Column(name = "promo_code", length = 64, updatable = false)
    private String promoCode;

    @Column(name = "statutory_claim_id", updatable = false)
    private UUID statutoryClaimId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private String payload;

    @Column(name = "line_count", nullable = false, updatable = false)
    private int lineCount;

    @Column(name = "held_by", nullable = false, updatable = false)
    private UUID heldBy;

    @Column(name = "held_at", nullable = false, updatable = false)
    private Instant heldAt;

    @Column(name = "recalled_at")
    private Instant recalledAt;

    @Column(name = "discarded_at")
    private Instant discardedAt;

    @Column(name = "discard_note", length = 280)
    private String discardNote;

    @Column(name = "client_request_id", nullable = false, updatable = false)
    private UUID clientRequestId;

    @Column(name = "recall_client_request_id")
    private UUID recallClientRequestId;

    @Column(name = "discard_client_request_id")
    private UUID discardClientRequestId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected HeldCart() {
    }

    /** The row one parked cart writes. The label is the cashier's own, trimmed by the request that carried it. */
    static HeldCart held(TenantId tenant, String label, OrderChannel channel, UUID tableId, String tableLabel,
            String promoCode, UUID statutoryClaimId, String payload, int lineCount, UUID heldBy,
            UUID clientRequestId, Instant now) {
        HeldCart cart = new HeldCart();
        cart.id = UUID.randomUUID();
        cart.restaurantId = tenant.value();
        cart.label = label;
        cart.state = HeldCartState.HELD;
        cart.channel = channel;
        cart.tableId = tableId;
        cart.tableLabel = tableLabel;
        cart.promoCode = promoCode;
        cart.statutoryClaimId = statutoryClaimId;
        cart.payload = payload;
        cart.lineCount = lineCount;
        cart.heldBy = heldBy;
        cart.heldAt = now;
        cart.clientRequestId = clientRequestId;
        cart.createdAt = now;
        cart.updatedAt = now;
        return cart;
    }

    /** A terminal has picked this cart up. Only a parked cart can be, which the caller's gate decides. */
    void recall(UUID clientRequestId, Instant now) {
        this.state = HeldCartState.RECALLED;
        this.recalledAt = now;
        this.recallClientRequestId = clientRequestId;
        this.updatedAt = now;
    }

    /**
     * The cart is thrown away. The row is kept so a replayed discard answers what it answered the first time, and
     * every read leaves a discarded cart out.
     */
    void discard(UUID clientRequestId, String note, Instant now) {
        this.discardedAt = now;
        this.discardClientRequestId = clientRequestId;
        this.discardNote = note;
        this.updatedAt = now;
    }

    boolean isDiscarded() {
        return discardedAt != null;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    String getLabel() {
        return label;
    }

    HeldCartState getState() {
        return state;
    }

    OrderChannel getChannel() {
        return channel;
    }

    UUID getTableId() {
        return tableId;
    }

    String getTableLabel() {
        return tableLabel;
    }

    String getPromoCode() {
        return promoCode;
    }

    UUID getStatutoryClaimId() {
        return statutoryClaimId;
    }

    String getPayload() {
        return payload;
    }

    int getLineCount() {
        return lineCount;
    }

    UUID getHeldBy() {
        return heldBy;
    }

    Instant getHeldAt() {
        return heldAt;
    }

    Instant getRecalledAt() {
        return recalledAt;
    }

    UUID getRecallClientRequestId() {
        return recallClientRequestId;
    }

    UUID getDiscardClientRequestId() {
        return discardClientRequestId;
    }
}
