package ph.quickdish.api.ordering;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.ordering.PricedOrder.PricedModifier;

/**
 * Starts a customer's checkout: prices the order on the server, stores it payment-pending with immutable item
 * snapshots, and hands back what the payment step needs. This is the whole of the use case in one transaction:
 * <ol>
 *   <li>Take a transaction-scoped advisory lock on {@code (restaurant, clientRequestId)}, so simultaneous requests
 *       with one key run one after another instead of racing. The unique constraint on that pair stays as the
 *       backstop.</li>
 *   <li>If the key was used, return the earlier order when the new request has the same content (same table and
 *       items; option order does not matter), or refuse with {@code 409} when the content differs. A repeated
 *       request is never priced again.</li>
 *   <li>Otherwise read the catalog and price the order in this transaction ({@link OrderPricingService}), take the
 *       next daily order number, and store the order, its snapshots and the first timeline entry.</li>
 * </ol>
 * Everything commits or rolls back together, so a refused or failed request leaves no order and consumes no number.
 *
 * <p>The order access token is generated here (256 random bits), only its SHA-256 is stored, and the plaintext
 * appears in the result of the request that created the order and nowhere else. A repeated request therefore
 * returns the same order without a token; the plaintext cannot be recovered.
 */
@Service
public class CheckoutService {

    private static final Logger LOG = LoggerFactory.getLogger(CheckoutService.class);
    private static final Pattern CLIENT_REQUEST_ID = Pattern.compile("[A-Za-z0-9_-]{%d,%d}"
            .formatted(OrderRules.CLIENT_REQUEST_ID_MIN, OrderRules.CLIENT_REQUEST_ID_MAX));
    private static final String FINGERPRINT_VERSION = "quickdish-checkout-v1";

    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderItemModifierRepository modifiers;
    private final OrderStatusEventRepository events;
    private final OrderPricingService pricing;
    private final OrderNumbers numbers;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final RandomGenerator random;

    @Autowired
    CheckoutService(OrderRepository orders, OrderItemRepository items, OrderItemModifierRepository modifiers,
            OrderStatusEventRepository events, OrderPricingService pricing, OrderNumbers numbers, JdbcClient jdbc,
            Clock clock) {
        this(orders, items, modifiers, events, pricing, numbers, jdbc, clock, new SecureRandom());
    }

    /** For tests that need a scripted source of randomness. */
    CheckoutService(OrderRepository orders, OrderItemRepository items, OrderItemModifierRepository modifiers,
            OrderStatusEventRepository events, OrderPricingService pricing, OrderNumbers numbers, JdbcClient jdbc,
            Clock clock, RandomGenerator random) {
        this.orders = orders;
        this.items = items;
        this.modifiers = modifiers;
        this.events = events;
        this.pricing = pricing;
        this.numbers = numbers;
        this.jdbc = jdbc;
        this.clock = clock;
        this.random = random;
    }

    /**
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} for a malformed key or an order that
     *         breaks a group's limits, {@code 409} when the key was used for a different request or the menu no
     *         longer matches the order
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PendingCheckout start(StartCheckoutCommand command) {
        Objects.requireNonNull(command, "command");
        TableResolution table = command.table();
        String key = requireClientRequestId(command.clientRequestId());
        TenantId tenant = table.tenantId();
        byte[] fingerprint = fingerprint(table.tableId(), command.items());

        lockRequestKey(tenant, key);
        Optional<Order> earlier = orders.findByRestaurantIdAndClientRequestId(tenant.value(), key);
        if (earlier.isPresent()) {
            return replay(earlier.get(), fingerprint);
        }

        PricedOrder priced = pricing.price(table, command.items());
        Instant now = clock.instant();
        LocalDate day = LocalDate.ofInstant(now, OrderNumbers.BUSINESS_ZONE);
        String orderNumber = numbers.next(tenant, day);
        String token = OrderTokens.generate(random);

        Order order = orders.saveAndFlush(Order.pending(tenant, table.tableId(), table.tableLabel(),
                table.restaurantName(), orderNumber, day, priced.totalCentavos(), key, fingerprint,
                OrderTokens.hash(token), now));
        storeSnapshots(tenant, order.getId(), priced, now);
        events.save(new OrderStatusEvent(tenant, order.getId(), 1, OrderStatus.AWAITING_PAYMENT, now));

        LOG.info("Pending order created orderNumber={} lines={} totalCentavos={}", orderNumber,
                priced.lines().size(), priced.totalCentavos());
        return new PendingCheckout(order.getId(), tenant, order.getPublicId(), orderNumber, order.getStatus(),
                priced.totalCentavos(), token, false);
    }

    private PendingCheckout replay(Order earlier, byte[] fingerprint) {
        if (!MessageDigest.isEqual(earlier.getRequestFingerprint(), fingerprint)) {
            throw OrderRules.requestKeyReused();
        }
        return new PendingCheckout(earlier.getId(), earlier.tenantId(), earlier.getPublicId(),
                earlier.getOrderNumber(), earlier.getStatus(), earlier.getTotalCentavos(), null, true);
    }

    private void storeSnapshots(TenantId tenant, UUID orderId, PricedOrder priced, Instant now) {
        int position = 0;
        for (PricedLine line : priced.lines()) {
            OrderItem item = items.save(new OrderItem(tenant, orderId, position++, line.productId(),
                    line.productName(), line.unitPriceCentavos(), line.quantity(), line.note(),
                    line.lineTotalCentavos(), now));
            int modifierPosition = 0;
            for (PricedModifier modifier : line.modifiers()) {
                modifiers.save(new OrderItemModifier(tenant, orderId, item.getId(), modifierPosition++,
                        modifier.groupId(), modifier.groupName(), modifier.optionId(), modifier.optionName(),
                        modifier.priceDeltaCentavos(), now));
            }
        }
    }

    private static String requireClientRequestId(String key) {
        if (key == null || !CLIENT_REQUEST_ID.matcher(key).matches()) {
            throw OrderRules.invalid("clientRequestId must be %d-%d characters: letters, digits, '_' or '-'."
                    .formatted(OrderRules.CLIENT_REQUEST_ID_MIN, OrderRules.CLIENT_REQUEST_ID_MAX));
        }
        return key;
    }

    /** Serialises requests that share a restaurant and key until the transaction ends. */
    private void lockRequestKey(TenantId tenant, String key) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                .param("lockKey", "checkout:" + tenant.value() + ":" + key)
                .query().listOfRows();
    }

    /**
     * SHA-256 of what the request asks for: the table and every line's product, quantity, trimmed note and option
     * set. Each field is length-prefixed, so no value can imitate another, and a line's options are sorted, so the
     * order the client listed them in does not matter. It deliberately contains no price: prices are the server's.
     */
    static byte[] fingerprint(UUID tableId, CheckoutItems items) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF(FINGERPRINT_VERSION);
            out.writeUTF(tableId.toString());
            out.writeInt(items.lines().size());
            for (Line line : items.lines()) {
                out.writeUTF(line.productId().toString());
                out.writeInt(line.quantity());
                byte[] note = line.note().getBytes(StandardCharsets.UTF_8);
                out.writeInt(note.length);
                out.write(note);
                List<UUID> options = line.optionIds().stream().sorted(Comparator.comparing(UUID::toString)).toList();
                out.writeInt(options.size());
                for (UUID option : options) {
                    out.writeUTF(option.toString());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
