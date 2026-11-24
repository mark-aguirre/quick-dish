package ph.quickdish.api.ordering;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Read access for the payment step: an order's total and charged lines, taken from its immutable snapshots. It changes
 * nothing, and it looks an order up by restaurant and id together, so another restaurant's order is simply absent.
 */
@Service
public class PayableOrderService {

    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderItemModifierRepository modifiers;

    PayableOrderService(OrderRepository orders, OrderItemRepository items, OrderItemModifierRepository modifiers) {
        this.orders = orders;
        this.items = items;
        this.modifiers = modifiers;
    }

    /**
     * @return the order, or empty when this restaurant has no such order
     * @throws IllegalStateException when the stored lines do not add up to the stored total (a data fault)
     */
    @Transactional(readOnly = true)
    public Optional<PayableOrder> find(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return orders.findByIdAndRestaurantId(orderId, tenant.value()).map(order -> {
            Map<UUID, List<String>> optionsByItem = new HashMap<>();
            for (OrderItemModifier modifier : modifiers.findByRestaurantIdAndOrderIdOrderByPositionAsc(
                    tenant.value(), orderId)) {
                optionsByItem.computeIfAbsent(modifier.getOrderItemId(), id -> new ArrayList<>())
                        .add(modifier.getOptionName());
            }
            List<PayableOrder.Line> lines = new ArrayList<>();
            long sum = 0;
            for (OrderItem item : items.findByRestaurantIdAndOrderIdOrderByPositionAsc(tenant.value(), orderId)) {
                if (item.getLineTotalCentavos() % item.getQuantity() != 0) {
                    throw new IllegalStateException("An order line total is not a whole number of units");
                }
                List<String> options = optionsByItem.getOrDefault(item.getId(), List.of());
                lines.add(new PayableOrder.Line(item.getProductName(),
                        options.isEmpty() ? null : options.stream().collect(Collectors.joining(", ")),
                        item.getLineTotalCentavos() / item.getQuantity(), item.getQuantity()));
                sum += item.getLineTotalCentavos();
            }
            if (sum != order.getTotalCentavos()) {
                throw new IllegalStateException("The order lines do not add up to the order total");
            }
            return new PayableOrder(order.getId(), tenant, order.getPublicId(), order.getOrderNumber(),
                    order.getStatus(), order.getTotalCentavos(), lines);
        });
    }
}
