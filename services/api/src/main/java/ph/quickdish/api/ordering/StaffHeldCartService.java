package ph.quickdish.api.ordering;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.diningtable.ServicePointService;
import ph.quickdish.api.diningtable.ServicePointService.ServicePoint;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.ordering.CheckoutRequest.ItemRequest;
import ph.quickdish.api.ordering.HeldCartViews.HeldBy;
import ph.quickdish.api.ordering.HeldCartViews.HeldCartPage;
import ph.quickdish.api.ordering.HeldCartViews.HeldCartSummary;
import ph.quickdish.api.ordering.HeldCartViews.HeldCartView;
import tools.jackson.databind.json.JsonMapper;

/**
 * Carts parked at the counter: holding one, listing them, picking one back up and throwing one away.
 *
 * <p>Nothing here prices anything, reserves anything or charges anybody. A held cart is the cashier's keystrokes
 * kept for later: it is re-priced against the live catalog by {@link StaffOrderEntryService#create} when it is
 * recalled and placed, which is why no amount is stored and why a cart held before a price change is still safe to
 * place after one.
 *
 * <p>Each of the three acts carries the caller's own request key and is read first, so a double-tapped button
 * replays the act rather than performing a second one. A recall takes the cart's row lock, which is what stops two
 * terminals keying the same sale; a discard keeps the row with {@code discarded_at} set, so a replayed discard can
 * answer what it answered the first time while every read still leaves the cart out.
 */
@Service
@PreAuthorize("hasAuthority('PERM_ORDER_CREATE')")
public class StaffHeldCartService {

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    private static final Logger LOG = LoggerFactory.getLogger(StaffHeldCartService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HeldCartRepository carts;
    private final OrderRepository orders;
    private final OrderItemRepository orderItems;
    private final OrderItemModifierRepository orderItemModifiers;
    private final ServicePointService servicePoints;
    private final AuditTrail audit;
    private final JdbcClient jdbc;
    private final Clock clock;

    StaffHeldCartService(HeldCartRepository carts, OrderRepository orders, OrderItemRepository orderItems,
            OrderItemModifierRepository orderItemModifiers, ServicePointService servicePoints, AuditTrail audit,
            JdbcClient jdbc, Clock clock) {
        this.carts = carts;
        this.orders = orders;
        this.orderItems = orderItems;
        this.orderItemModifiers = orderItemModifiers;
        this.servicePoints = servicePoints;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Parks the cart in progress. A repeat of the same request key answers with the cart it already held.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} for a cart that holds nothing or a
     *         channel and table that disagree, {@code 404} when the table is unknown, inactive, another
     *         restaurant's or the counter itself, {@code 409} when the restaurant is already holding the most
     *         carts it may or the request key did something else
     */
    @Transactional
    public HeldCartView hold(HoldCartRequest request) {
        Objects.requireNonNull(request, "request");
        OrderChannel channel = request.requireStaffChannel();
        HeldCartPayload payload = request.payload();
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();

        Optional<HeldCart> replay = carts.findByRestaurantIdAndClientRequestId(tenant.value(),
                request.clientRequestId());
        if (replay.isPresent()) {
            HeldCart held = replay.get();
            if (held.isDiscarded()) {
                throw HeldCartRules.requestKeyReused();
            }
            LOG.debug("Hold replayed cartId={}", held.getId());
            return view(tenant, held, true);
        }
        if (carts.countByRestaurantIdAndStateAndDiscardedAtIsNull(tenant.value(), HeldCartState.HELD)
                >= HeldCartRules.MAX_HELD_CARTS) {
            throw HeldCartRules.limitReached();
        }

        // The same resolution the staff order path performs, so a cart can only name a table a sale could.
        ServicePoint place = channel.namesATable()
                ? servicePoints.diningTable(tenant, request.tableId()).orElseThrow(OrderRules::tableUnavailable)
                : null;
        HeldCart held = carts.saveAndFlush(HeldCart.held(tenant, request.label(), channel,
                place == null ? null : place.tableId(), place == null ? null : place.label(),
                request.promoCode(), request.statutoryClaimId(), JSON.writeValueAsString(payload),
                payload.lineCount(), actor, request.clientRequestId(), clock.instant()));
        LOG.info("Cart held channel={} lineCount={}", channel, payload.lineCount());
        return view(tenant, held, false);
    }

    /** One page of this restaurant's parked carts, newest first. A discarded cart is on no page. */
    @Transactional(readOnly = true)
    public HeldCartPage list(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw OrderRules.invalid("page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        TenantId tenant = TenantContext.requireTenantId();
        List<HeldCart> rows = carts.findByRestaurantIdAndDiscardedAtIsNullOrderByHeldAtDesc(tenant.value(),
                PageRequest.of(page, size));
        long total = carts.countByRestaurantIdAndDiscardedAtIsNull(tenant.value());
        Map<UUID, String> names = displayNames(tenant, rows.stream().map(HeldCart::getHeldBy).toList());
        List<HeldCartSummary> items = rows.stream()
                .map(cart -> new HeldCartSummary(cart.getId(), cart.getLabel(), cart.getState(), cart.getChannel(),
                        cart.getTableLabel(), cart.getLineCount(),
                        new HeldBy(cart.getHeldBy(), names.get(cart.getHeldBy())), cart.getHeldAt()))
                .toList();
        return new HeldCartPage(items, page, size, total, (int) ((total + size - 1) / size));
    }

    /**
     * Picks a parked cart back up, so the point of sale can reload its lines. It places no order and takes no
     * money: the cashier still reviews and confirms, and the server prices it then.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such live
     *         cart, {@code 409} when another terminal already picked it up or the request key did something else
     */
    @Transactional
    public HeldCartView recall(UUID cartId, UUID clientRequestId) {
        Objects.requireNonNull(cartId, "cartId");
        Objects.requireNonNull(clientRequestId, "clientRequestId");
        TenantId tenant = TenantContext.requireTenantId();
        HeldCart cart = live(tenant, cartId);
        if (clientRequestId.equals(cart.getRecallClientRequestId())) {
            LOG.debug("Recall replayed cartId={}", cart.getId());
            return view(tenant, cart, true);
        }
        if (cart.getState() == HeldCartState.RECALLED) {
            throw HeldCartRules.alreadyRecalled();
        }
        if (carts.existsByRestaurantIdAndRecallClientRequestId(tenant.value(), clientRequestId)) {
            throw HeldCartRules.requestKeyReused();
        }
        cart.recall(clientRequestId, clock.instant());
        LOG.info("Cart recalled lineCount={}", cart.getLineCount());
        return view(tenant, carts.saveAndFlush(cart), false);
    }

    /**
     * Throws a parked cart away and records {@code HELD_CART_DISCARDED}. Nothing is refunded and nothing is
     * cancelled: a held cart never charged anybody.
     *
     * @return true when this request key had already discarded this cart, so nothing was discarded now
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such live
     *         cart, {@code 409} when the request key did something else
     */
    @Transactional
    public boolean discard(UUID cartId, UUID clientRequestId, String note) {
        Objects.requireNonNull(cartId, "cartId");
        Objects.requireNonNull(clientRequestId, "clientRequestId");
        TenantId tenant = TenantContext.requireTenantId();
        HeldCart cart = carts.lockByRestaurantIdAndId(tenant.value(), cartId)
                .orElseThrow(HeldCartRules::notFound);
        if (cart.isDiscarded()) {
            // A replay answers what it answered the first time; any other key is told what every other caller is
            // told about a cart that is gone.
            if (clientRequestId.equals(cart.getDiscardClientRequestId())) {
                return true;
            }
            throw HeldCartRules.notFound();
        }
        if (carts.existsByRestaurantIdAndDiscardClientRequestId(tenant.value(), clientRequestId)) {
            throw HeldCartRules.requestKeyReused();
        }
        cart.discard(clientRequestId, OrderRules.validatedNote(note), clock.instant());
        carts.saveAndFlush(cart);
        audit.record(AuditEvent.HELD_CART_DISCARDED, cart.getId(), cart.getLabel(),
                AuditDetails.of(AuditEvent.HELD_CART_DISCARDED)
                        .number("lineCount", cart.getLineCount())
                        .build(),
                clientRequestId, null);
        LOG.info("Cart discarded lineCount={}", cart.getLineCount());
        return false;
    }

    /**
     * Parks one order's own lines as a cart, which is what the Payments recovery queue's <em>Recreate order</em>
     * produces: the counter recalls it, reviews it with the customer and places it, so the sale is priced again
     * from scratch rather than resurrected.
     *
     * <p>Only the order's plain lines are carried. A bundle cannot be rebuilt from an order's snapshots — the
     * campaign revision and the group each choice was made in are not on them — so an order that carries one is
     * refused rather than re-keyed as separate lines at menu price, which would quietly drop the bundle's
     * discount. The promotion code and the statutory claim are not carried either: a cancelled order's claim
     * verified nothing, and a code is re-entered against the live campaign.
     *
     * @return the parked cart
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the restaurant has no such order,
     *         {@code 409} when the order cannot be re-keyed or the request key did something else
     */
    @Transactional
    public HeldCartView holdFromOrder(TenantId tenant, UUID orderId, UUID clientRequestId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(clientRequestId, "clientRequestId");
        UUID actor = CurrentStaff.current().userId();
        Optional<HeldCart> replay = carts.findByRestaurantIdAndClientRequestId(tenant.value(), clientRequestId);
        if (replay.isPresent() && !replay.get().isDiscarded()) {
            return view(tenant, replay.get(), true);
        }
        Order order = orders.findByIdAndRestaurantId(orderId, tenant.value())
                .orElseThrow(HeldCartRules::notFound);
        if (!order.getChannel().isStaffEntered()) {
            throw OrderRules.orderNotRecreatable(
                    "Only an order keyed at the counter can be recreated here.");
        }
        if (carts.countByRestaurantIdAndStateAndDiscardedAtIsNull(tenant.value(), HeldCartState.HELD)
                >= HeldCartRules.MAX_HELD_CARTS) {
            throw HeldCartRules.limitReached();
        }
        HeldCartPayload payload = new HeldCartPayload(linesOf(tenant, orderId), List.of());
        HeldCart held = carts.saveAndFlush(HeldCart.held(tenant, "Order " + order.getOrderNumber(),
                order.getChannel(), order.getTableId(), order.getTableLabel(), null, null,
                JSON.writeValueAsString(payload), payload.lineCount(), actor, clientRequestId, clock.instant()));
        LOG.info("Order re-keyed as a held cart orderNumber={} lineCount={}", order.getOrderNumber(),
                payload.lineCount());
        return view(tenant, held, false);
    }

    /**
     * One order's plain lines as cart items, with the options each was ordered with. A bundle line refuses the
     * whole act, because half a bundle is not the sale the customer agreed to.
     */
    private List<ItemRequest> linesOf(TenantId tenant, UUID orderId) {
        List<OrderItem> items = orderItems.findByRestaurantIdAndOrderIdOrderByPositionAsc(tenant.value(), orderId);
        if (items.isEmpty()) {
            throw OrderRules.orderNotRecreatable("This order has no lines to re-key.");
        }
        if (items.stream().anyMatch(item -> item.getBundleInstanceId() != null)) {
            throw OrderRules.orderNotRecreatable(
                    "This order carries a bundle, so key it again from the menu rather than from the order.");
        }
        Map<UUID, List<UUID>> options = new HashMap<>();
        for (OrderItemModifier modifier : orderItemModifiers.findByRestaurantIdAndOrderIdOrderByPositionAsc(
                tenant.value(), orderId)) {
            options.computeIfAbsent(modifier.getOrderItemId(), key -> new ArrayList<>())
                    .add(modifier.getOptionId());
        }
        return items.stream()
                .map(item -> new ItemRequest(item.getProductId(), item.getQuantity(), item.getNote(),
                        options.getOrDefault(item.getId(), List.of())))
                .toList();
    }

    /** The cart, with its payload read back, as the point of sale reloads it. */
    private HeldCartView view(TenantId tenant, HeldCart cart, boolean replayed) {
        HeldCartPayload payload = JSON.readValue(cart.getPayload(), HeldCartPayload.class);
        return new HeldCartView(cart.getId(), cart.getLabel(), cart.getState(), cart.getChannel(),
                cart.getTableId(), cart.getTableLabel(), cart.getLineCount(), payload.items(), payload.bundles(),
                cart.getPromoCode(), cart.getStatutoryClaimId(),
                new HeldBy(cart.getHeldBy(), displayNames(tenant, List.of(cart.getHeldBy())).get(cart.getHeldBy())),
                cart.getHeldAt(), cart.getRecalledAt(), replayed);
    }

    /** This restaurant's own names for the members who parked these carts, read in one query. */
    private Map<UUID, String> displayNames(TenantId tenant, List<UUID> staffIds) {
        if (staffIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        jdbc.sql("select id, display_name from staff_users where restaurant_id = :tenant and id in (:ids)")
                .param("tenant", tenant.value())
                .param("ids", staffIds.stream().distinct().toList())
                .query((rs, row) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("display_name")))
                .list()
                .forEach(entry -> names.put(entry.getKey(), entry.getValue()));
        return names;
    }

    /** A cart this restaurant still holds, which is the only kind any caller may act on. */
    private HeldCart live(TenantId tenant, UUID cartId) {
        HeldCart cart = carts.lockByRestaurantIdAndId(tenant.value(), cartId)
                .orElseThrow(HeldCartRules::notFound);
        if (cart.isDiscarded()) {
            throw HeldCartRules.notFound();
        }
        return cart;
    }
}
