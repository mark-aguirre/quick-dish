package ph.quickdish.api.ordering;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * A customer's order at one table. It is created {@link OrderStatus#AWAITING_PAYMENT} with its total fixed by the
 * server; the items it contains are immutable snapshots stored in {@link OrderItem} and {@link OrderItemModifier}.
 * Only the status (and the version that guards it) changes later. The access token is held as its SHA-256 (for lookup)
 * and as an AES-GCM sealed copy bound to this restaurant and order, opened only when the same checkout request is
 * repeated.
 */
@Entity
@Table(name = "orders")
class Order implements TenantScoped {

    /** Assigned before the insert: the sealed access token is bound to it. */
    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "public_id", nullable = false, updatable = false)
    private UUID publicId;

    /**
     * Where the order came from, fixed at creation like the table and tab columns beside it. The database checks
     * that a staff channel names an author and that {@code DINE_IN_QR} names none.
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private OrderChannel channel;

    /** The staff member who entered the order, or null for a diner's own order. */
    @Column(name = "created_by_staff_id", updatable = false)
    private UUID createdByStaffId;

    /**
     * The table as the diner saw it. It is a snapshot taken at placement and is rewritten in exactly one case: a
     * tab that moves to another table takes its live rounds with it, because otherwise the kitchen board and the
     * printed ticket would keep naming the old table and the cook would deliver the food to the wrong one.
     */
    @Column(name = "table_id", nullable = false)
    private UUID tableId;

    @Column(name = "table_label", nullable = false)
    private String tableLabel;

    @Column(name = "chair_id", updatable = false)
    private UUID chairId;

    @Column(name = "chair_label", updatable = false)
    private String chairLabel;

    @Column(name = "restaurant_name", nullable = false, updatable = false)
    private String restaurantName;

    @Column(name = "order_number", nullable = false, updatable = false)
    private String orderNumber;

    @Column(name = "order_date", nullable = false, updatable = false)
    private LocalDate orderDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OrderStatus status;

    /** Optimistic lock: two writers of one order cannot both succeed from the same state. */
    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "total_centavos", nullable = false, updatable = false)
    private long totalCentavos;

    /**
     * The service charge rate in force when this order was created, in basis points. It is snapshotted and never
     * updatable, so a restaurant that changes its rate tomorrow does not change what this diner was charged.
     */
    @Column(name = "service_charge_rate_bp", nullable = false, updatable = false)
    private int serviceChargeRateBp;

    /**
     * The service charge this order carries, which is {@code ServiceCharge.on(totalCentavos, rate)}. Like
     * {@code total_centavos} it is written by the calculation path's own SQL while the order is unfrozen, so it is
     * not updatable through JPA either: the two amounts have exactly one writer and cannot drift apart.
     */
    @Column(name = "service_charge_centavos", nullable = false, updatable = false)
    private long serviceChargeCentavos;

    @Column(name = "current_calculation_snapshot_id")
    private UUID currentCalculationSnapshotId;

    @Column(name = "frozen_calculation_snapshot_id")
    private UUID frozenCalculationSnapshotId;

    @Column(name = "calculation_frozen_at")
    private Instant calculationFrozenAt;

    /**
     * The tab this order is a round of, or null for an ordinary pay-per-order order. Both tab columns are set
     * together or not at all, which the database checks.
     */
    @Column(name = "tab_id", updatable = false)
    private UUID tabId;

    @Column(name = "tab_round_sequence", updatable = false)
    private Integer tabRoundSequence;

    @Column(name = "client_request_id", nullable = false, updatable = false)
    private UUID clientRequestId;

    @Column(name = "request_fingerprint", nullable = false, updatable = false)
    private byte[] requestFingerprint;

    @Column(name = "access_token_hash", nullable = false, updatable = false)
    private byte[] accessTokenHash;

    @Column(name = "access_token_key_version", nullable = false, updatable = false)
    private int accessTokenKeyVersion;

    @Column(name = "access_token_nonce", nullable = false, updatable = false)
    private byte[] accessTokenNonce;

    @Column(name = "access_token_ciphertext", nullable = false, updatable = false)
    private byte[] accessTokenCiphertext;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Order() {
    }

    private Order(UUID restaurantId) {
        this.restaurantId = restaurantId;
    }

    /**
     * A new payment-pending order; every value has already been validated and priced.
     *
     * @param channel where the order came from, which decides whether it names an author and whether it has a chair
     * @param createdByStaffId the staff member who entered it, required for a staff channel and forbidden for
     *        {@code DINE_IN_QR}
     */
    static Order pending(TenantId tenantId, UUID id, OrderChannel channel, UUID createdByStaffId, UUID tableId,
            String tableLabel, UUID chairId, String chairLabel, String restaurantName, String orderNumber,
            LocalDate orderDate, long totalCentavos, int serviceChargeRateBp, UUID clientRequestId,
            byte[] requestFingerprint, byte[] accessTokenHash, EncryptedValue sealedAccessToken, Instant now) {
        Objects.requireNonNull(channel, "channel");
        if (channel.isStaffEntered() == (createdByStaffId == null)) {
            throw new IllegalArgumentException("A staff-entered order names its author, and only one does");
        }
        Order order = new Order(tenantId.value());
        order.id = id;
        order.publicId = UUID.randomUUID();
        order.channel = channel;
        order.createdByStaffId = createdByStaffId;
        order.tableId = tableId;
        order.tableLabel = tableLabel;
        // A staff-entered order has no chair: the cashier names a table, or the counter. Both columns are nullable
        // for the legacy table orders that predate chairs, so nothing downstream changes.
        order.chairId = channel.isStaffEntered() ? chairId : Objects.requireNonNull(chairId, "chairId");
        order.chairLabel = channel.isStaffEntered() ? chairLabel
                : Objects.requireNonNull(chairLabel, "chairLabel");
        order.restaurantName = restaurantName;
        order.orderNumber = orderNumber;
        order.orderDate = orderDate;
        order.status = OrderStatus.AWAITING_PAYMENT;
        order.totalCentavos = totalCentavos;
        order.serviceChargeRateBp = serviceChargeRateBp;
        // The amount is left at zero here on purpose: the calculation path writes it in this same transaction,
        // from this rate and the payable it settles on, and is the one writer of both amounts thereafter.
        order.serviceChargeCentavos = 0;
        order.clientRequestId = clientRequestId;
        order.requestFingerprint = requestFingerprint;
        order.accessTokenHash = accessTokenHash;
        order.accessTokenKeyVersion = sealedAccessToken.keyVersion();
        order.accessTokenNonce = sealedAccessToken.nonce();
        order.accessTokenCiphertext = sealedAccessToken.ciphertext();
        order.createdAt = now;
        order.updatedAt = now;
        return order;
    }

    /**
     * A round of a table's tab: the same order in every respect except that it is created already
     * {@link OrderStatus#NEW} and carries no payment of its own. {@code NEW} is the honest status, because the
     * kitchen is cooking it the moment it is placed; {@code AWAITING_PAYMENT} would be a statement the kitchen
     * board filter would then have to be taught to disbelieve.
     *
     * <p>Its service charge rate is deliberately zero: the charge is computed once on the whole tab, so a rate on
     * the round as well would double-count it.
     *
     * @param channel who placed the round: {@code DINE_IN_QR} for a diner at a chair, {@code DINE_IN_STAFF} for a
     *        cashier keying it at the counter. A staff-entered round names its author and carries no chair, which
     *        is the rule {@link #pending} already applies to every staff channel
     * @param createdByStaffId the cashier who keyed it, required for a staff channel and forbidden for a diner's
     */
    static Order round(TenantId tenantId, UUID id, OrderChannel channel, UUID createdByStaffId, UUID tabId,
            int roundSequence, UUID tableId, String tableLabel, UUID chairId, String chairLabel,
            String restaurantName, String orderNumber, LocalDate orderDate, long totalCentavos,
            UUID clientRequestId, byte[] requestFingerprint, byte[] accessTokenHash,
            EncryptedValue sealedAccessToken, Instant now) {
        Order order = pending(tenantId, id, channel, createdByStaffId, tableId, tableLabel, chairId,
                chairLabel, restaurantName, orderNumber, orderDate, totalCentavos, 0, clientRequestId,
                requestFingerprint, accessTokenHash, sealedAccessToken, now);
        order.status = OrderStatus.NEW;
        order.tabId = Objects.requireNonNull(tabId, "tabId");
        order.tabRoundSequence = roundSequence;
        return order;
    }

    /**
     * The party changed tables, so this round's ticket goes with them. Only the header moves: {@code order_items}
     * and their modifiers are immutable by trigger and are never touched.
     */
    void moveToTable(UUID tableId, String tableLabel, Instant now) {
        this.tableId = Objects.requireNonNull(tableId, "tableId");
        this.tableLabel = Objects.requireNonNull(tableLabel, "tableLabel");
        this.updatedAt = now;
    }

    /**
     * The payment was confirmed: the order enters the kitchen's queue as {@link OrderStatus#NEW}. Only an order that
     * is still awaiting payment can be released, so a repeat cannot release it a second time.
     */
    void releaseToKitchen(Instant now) {
        if (status != OrderStatus.AWAITING_PAYMENT) {
            throw new IllegalStateException("Order is %s, expected AWAITING_PAYMENT".formatted(status));
        }
        this.status = OrderStatus.NEW;
        this.updatedAt = now;
    }

    /**
     * The order was released with no work for anyone to do: every one of its lines needs no ticket, so it is ready
     * the moment it reaches the kitchen and no board ever shows it. Only an order that is {@link OrderStatus#NEW}
     * may take this step, which is the state the release it follows has just put it in.
     *
     * <p>It is a method of its own rather than a relaxed {@link OrderStatus#kitchenSuccessor()}, because that
     * would also let a cook's single tap jump an ordinary order from {@code NEW} straight to {@code COMPLETED}.
     * This is the only path from {@code NEW} to {@code COMPLETED} in the product.
     */
    void completeWithoutPreparation(Instant now) {
        if (status != OrderStatus.NEW) {
            throw new IllegalStateException("Order is %s, expected NEW".formatted(status));
        }
        this.status = OrderStatus.COMPLETED;
        this.updatedAt = now;
    }

    /**
     * The order will not be paid: its checkout was closed unpaid, so it leaves {@link OrderStatus#AWAITING_PAYMENT}
     * for {@link OrderStatus#PAYMENT_FAILED} and can never reach the kitchen. Only an order that is still awaiting
     * payment can fail, so this cannot undo a release.
     */
    void failPayment(Instant now) {
        if (status != OrderStatus.AWAITING_PAYMENT) {
            throw new IllegalStateException("Order is %s, expected AWAITING_PAYMENT".formatted(status));
        }
        this.status = OrderStatus.PAYMENT_FAILED;
        this.updatedAt = now;
    }

    /**
     * The restaurant cancelled the order: it leaves the kitchen for good. Only a
     * {@linkplain OrderStatus#isCancellable() cancellable} state may be cancelled, so a completed order and an
     * already cancelled one are both refused and this cannot undo anything.
     */
    void cancel(Instant now) {
        if (!status.isCancellable()) {
            throw new IllegalStateException("Order is %s, it cannot be cancelled".formatted(status));
        }
        this.status = OrderStatus.CANCELLED;
        this.updatedAt = now;
    }

    /**
     * The order was amended without its status moving: units left its ticket. Nothing but the version and the
     * change time moves, so a caller holding the version it read is refused on its next attempt.
     */
    void amend(Instant now) {
        this.updatedAt = now;
    }

    /**
     * The kitchen moves the order one step: only to the {@linkplain OrderStatus#kitchenSuccessor() next state of its
     * workflow}. An order that is not paid has no successor, so it can never be moved here.
     */
    void advanceTo(OrderStatus target, Instant now) {
        if (!status.kitchenSuccessor().filter(target::equals).isPresent()) {
            throw new IllegalStateException("Order is %s, it cannot move to %s".formatted(status, target));
        }
        this.status = target;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getPublicId() {
        return publicId;
    }

    OrderChannel getChannel() {
        return channel;
    }

    /** The staff member who entered the order, or null for a diner's own order. */
    UUID getCreatedByStaffId() {
        return createdByStaffId;
    }

    UUID getTableId() {
        return tableId;
    }

    String getTableLabel() {
        return tableLabel;
    }

    /** The tab this order is a round of, or null when it is an ordinary pay-per-order order. */
    UUID getTabId() {
        return tabId;
    }

    /** This round's place on its tab, counted from one, or null when the order is not a round. */
    Integer getTabRoundSequence() {
        return tabRoundSequence;
    }

    UUID getChairId() {
        return chairId;
    }

    String getChairLabel() {
        return chairLabel;
    }

    String getRestaurantName() {
        return restaurantName;
    }

    String getOrderNumber() {
        return orderNumber;
    }

    OrderStatus getStatus() {
        return status;
    }

    /** The optimistic-lock version: it grows by one with every committed change of this row. */
    long getVersion() {
        return version;
    }

    long getTotalCentavos() {
        return totalCentavos;
    }

    int getServiceChargeRateBp() {
        return serviceChargeRateBp;
    }

    long getServiceChargeCentavos() {
        return serviceChargeCentavos;
    }

    UUID getCurrentCalculationSnapshotId() {
        return currentCalculationSnapshotId;
    }

    UUID getFrozenCalculationSnapshotId() {
        return frozenCalculationSnapshotId;
    }

    Instant getCalculationFrozenAt() {
        return calculationFrozenAt;
    }



    /** The sealed access token as stored; only {@link OrderTokenSealer} opens it. */
    EncryptedValue sealedAccessToken() {
        return new EncryptedValue(accessTokenKeyVersion, accessTokenNonce, accessTokenCiphertext);
    }

    byte[] getAccessTokenHash() {
        return accessTokenHash;
    }

    byte[] getRequestFingerprint() {
        return requestFingerprint;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    Instant getUpdatedAt() {
        return updatedAt;
    }
}
