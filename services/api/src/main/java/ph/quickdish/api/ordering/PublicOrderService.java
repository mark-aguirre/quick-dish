package ph.quickdish.api.ordering;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.PublicOrderView.Item;
import ph.quickdish.api.ordering.PublicOrderView.Modifier;
import ph.quickdish.api.ordering.PublicOrderView.TimelineEntry;

/**
 * Lets the holder of an order token read their order. The pair (public id, token) is the only way in: the order is
 * found only when the public id AND the SHA-256 of the token match the same row, and that row's own restaurant then
 * scopes every later read. Missing, malformed, wrong and another order's token are all the same empty result.
 */
@Service
public class PublicOrderService {

    private static final String CURRENCY = "PHP";

    private final JdbcClient jdbc;
    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderItemModifierRepository modifiers;
    private final OrderStatusEventRepository events;

    PublicOrderService(JdbcClient jdbc, OrderRepository orders, OrderItemRepository items,
            OrderItemModifierRepository modifiers, OrderStatusEventRepository events) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.items = items;
        this.modifiers = modifiers;
        this.events = events;
    }

    /**
     * @param publicId the order's public id from the URL; anything, including null
     * @param token the {@code X-Order-Token} value; anything, including null
     * @return the order when the token belongs to it, otherwise empty
     */
    @Transactional(readOnly = true)
    public Optional<PublicOrderView> find(String publicId, String token) {
        return authorize(publicId, token)
                .flatMap(order -> view(new Holder(order.orderId(), order.tenantId().value())));
    }

    /** Validates the public-id/token pair without exposing whether either value exists. */
    @Transactional(readOnly = true)
    public Optional<AuthorizedOrder> authorize(String publicId, String token) {
        if (!OrderTokens.isWellFormed(token)) {
            return Optional.empty();
        }
        Optional<UUID> id = parse(publicId);
        if (id.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("select id, restaurant_id from orders where public_id = :publicId "
                        + "and access_token_hash = :hash")
                .param("publicId", id.get())
                .param("hash", OrderTokens.hash(token))
                .query((rs, row) -> new AuthorizedOrder(rs.getObject("id", UUID.class),
                        new TenantId(rs.getObject("restaurant_id", UUID.class))))
                .optional();
    }

    private Optional<PublicOrderView> view(Holder holder) {
        return orders.findByIdAndRestaurantId(holder.orderId(), holder.restaurantId()).map(order -> {
            Map<UUID, List<Modifier>> chosen = new HashMap<>();
            modifiers.findByRestaurantIdAndOrderIdOrderByPositionAsc(holder.restaurantId(), holder.orderId())
                    .forEach(modifier -> chosen.computeIfAbsent(modifier.getOrderItemId(), key -> new ArrayList<>())
                            .add(new Modifier(modifier.getGroupName(), modifier.getOptionName(),
                                    modifier.getPriceDeltaCentavos())));
            List<Item> lines = items
                    .findByRestaurantIdAndOrderIdOrderByPositionAsc(holder.restaurantId(), holder.orderId())
                    .stream()
                    .map(item -> new Item(item.getProductName(), item.getQuantity(), item.getUnitPriceCentavos(),
                            item.getNote(), item.getLineTotalCentavos(),
                            List.copyOf(chosen.getOrDefault(item.getId(), List.of()))))
                    .toList();
            List<TimelineEntry> timeline = events
                    .findByRestaurantIdAndOrderIdOrderBySequenceAsc(holder.restaurantId(), holder.orderId())
                    .stream().map(event -> new TimelineEntry(event.getStatus(), event.getOccurredAt())).toList();
            return new PublicOrderView(order.getPublicId(), order.getOrderNumber(), order.getStatus(),
                    order.getTotalCentavos(), CURRENCY, new PublicOrderView.Restaurant(order.getRestaurantName()),
                    new PublicOrderView.Table(order.getTableLabel()),
                    order.getChairLabel() == null ? null : new PublicOrderView.Chair(order.getChairLabel()),
                    order.getCreatedAt(), lines, timeline);
        });
    }

    private static Optional<UUID> parse(String publicId) {
        try {
            return Optional.of(UUID.fromString(publicId));
        } catch (IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }

    /** Internal identity returned only after the public token is verified. */
    public record AuthorizedOrder(UUID orderId, TenantId tenantId) {
    }

    private record Holder(UUID orderId, UUID restaurantId) {
    }
}
