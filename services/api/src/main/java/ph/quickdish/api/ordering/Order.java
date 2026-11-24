package ph.quickdish.api.ordering;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * A customer's order at one table. It is created {@link OrderStatus#AWAITING_PAYMENT} with its total fixed by the
 * server; the items it contains are immutable snapshots stored in {@link OrderItem} and {@link OrderItemModifier}.
 * Only the status (and the version that guards it) changes later. The access token is held only as its SHA-256.
 */
@Entity
@Table(name = "orders")
class Order implements TenantScoped {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "public_id", nullable = false, updatable = false)
    private UUID publicId;

    @Column(name = "table_id", nullable = false, updatable = false)
    private UUID tableId;

    @Column(name = "table_label", nullable = false, updatable = false)
    private String tableLabel;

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

    @Column(name = "client_request_id", nullable = false, updatable = false)
    private String clientRequestId;

    @Column(name = "request_fingerprint", nullable = false, updatable = false)
    private byte[] requestFingerprint;

    @Column(name = "access_token_hash", nullable = false, updatable = false)
    private byte[] accessTokenHash;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Order() {
    }

    private Order(UUID restaurantId) {
        this.restaurantId = restaurantId;
    }

    /** A new payment-pending order; every value has already been validated and priced. */
    static Order pending(TenantId tenantId, UUID tableId, String tableLabel, String restaurantName,
            String orderNumber, LocalDate orderDate, long totalCentavos, String clientRequestId,
            byte[] requestFingerprint, byte[] accessTokenHash, Instant now) {
        Order order = new Order(tenantId.value());
        order.publicId = UUID.randomUUID();
        order.tableId = tableId;
        order.tableLabel = tableLabel;
        order.restaurantName = restaurantName;
        order.orderNumber = orderNumber;
        order.orderDate = orderDate;
        order.status = OrderStatus.AWAITING_PAYMENT;
        order.totalCentavos = totalCentavos;
        order.clientRequestId = clientRequestId;
        order.requestFingerprint = requestFingerprint;
        order.accessTokenHash = accessTokenHash;
        order.createdAt = now;
        order.updatedAt = now;
        return order;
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

    String getTableLabel() {
        return tableLabel;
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

    long getTotalCentavos() {
        return totalCentavos;
    }

    byte[] getRequestFingerprint() {
        return requestFingerprint;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
