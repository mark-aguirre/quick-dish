package ph.quickdish.api.ordering;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One option chosen on an order line, as sold: group and option names and the price delta copied at checkout.
 * Immutable like {@link OrderItem}; the group and option ids are provenance only.
 */
@Entity
@Table(name = "order_item_modifiers")
class OrderItemModifier implements TenantScoped {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "order_item_id", nullable = false, updatable = false)
    private UUID orderItemId;

    @Column(nullable = false, updatable = false)
    private int position;

    @Column(name = "group_id", nullable = false, updatable = false)
    private UUID groupId;

    @Column(name = "group_name", nullable = false, updatable = false)
    private String groupName;

    @Column(name = "option_id", nullable = false, updatable = false)
    private UUID optionId;

    @Column(name = "option_name", nullable = false, updatable = false)
    private String optionName;

    @Column(name = "price_delta_centavos", nullable = false, updatable = false)
    private long priceDeltaCentavos;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OrderItemModifier() {
    }

    OrderItemModifier(TenantId tenantId, UUID orderId, UUID orderItemId, int position, UUID groupId,
            String groupName, UUID optionId, String optionName, long priceDeltaCentavos, Instant now) {
        this.restaurantId = tenantId.value();
        this.orderId = orderId;
        this.orderItemId = orderItemId;
        this.position = position;
        this.groupId = groupId;
        this.groupName = groupName;
        this.optionId = optionId;
        this.optionName = optionName;
        this.priceDeltaCentavos = priceDeltaCentavos;
        this.createdAt = now;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getOrderItemId() {
        return orderItemId;
    }

    int getPosition() {
        return position;
    }

    String getGroupName() {
        return groupName;
    }

    /** The catalog option that was chosen, which is what re-keying this line as a cart item sends again. */
    UUID getOptionId() {
        return optionId;
    }

    String getOptionName() {
        return optionName;
    }

    long getPriceDeltaCentavos() {
        return priceDeltaCentavos;
    }
}
