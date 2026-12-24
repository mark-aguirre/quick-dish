package ph.quickdish.api.ordering;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.ProductStockService;
import ph.quickdish.api.catalog.ProductStockService.StockDemand;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.OrderableTableService;
import ph.quickdish.api.diningtable.OrderableTableService.OrderableTable;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.ClaimConsentChannel;
import ph.quickdish.api.discount.MerchantAdjustment;
import ph.quickdish.api.discount.ServiceCharge;
import ph.quickdish.api.discount.StatutoryCalculation;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.discount.StatutoryDiscountService.CurrentCalculation;
import ph.quickdish.api.discount.StatutoryDiscountService.PendingClaim;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.UnlawfulDiscountPreferenceException;
import ph.quickdish.api.kitchen.StationQuery;
import ph.quickdish.api.kitchen.StationQuery.Routing;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.ordering.PricedOrder.PricedModifier;
import ph.quickdish.api.promotion.BundleSelection;
import ph.quickdish.api.promotion.PromotionApplicationService;
import ph.quickdish.api.promotion.PromotionApplicationService.OrderBundles;
import ph.quickdish.api.promotion.PromotionApplicationService.OrderPromotions;
import ph.quickdish.api.promotion.PromotionContext.BundleInstance;
import ph.quickdish.api.payment.SettlementLedger;
import ph.quickdish.api.promotion.PromotionReservationService;
import ph.quickdish.api.tenant.OrderingMode;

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
 *   <li>Otherwise re-read the table and its restaurant under a shared lock (both must still be active; their current
 *       names are what the order stores), read the catalog under the restaurant's shared menu-version lock and price
 *       the order in this transaction ({@link OrderPricingService}), take the next daily order number, and store the
 *       order, its snapshots and the first timeline entry.</li>
 *   <li>Evaluate the restaurant's live merchant promotions once against those trusted prices, store what they took
 *       off each line and the immutable applications behind it, and only then run the statutory Senior Citizen/PWD
 *       calculation from the resulting net line amounts. A replay never evaluates again, so a campaign that was
 *       edited, paused or archived in between cannot change a stored order. A Buy X Get Y or free-item campaign
 *       may also add a reward line, which is stored at catalog gross with that campaign's adjustment on it.</li>
 *   <li>Take the units of every final line off the products whose stock the restaurant tracks, each by one
 *       conditional UPDATE, so two orders racing for the last unit can never both get it. A product that cannot
 *       cover its demand refuses the whole request with {@code 409 product-sold-out}. Untracked products are
 *       unaffected, which is why a restaurant that counts nothing sees no change at all.</li>
 * </ol>
 * Everything commits or rolls back together, so a refused or failed request leaves no order and consumes no number.
 *
 * <p>The order access token is generated here (256 random bits). The order stores its SHA-256 and an AES-GCM sealed
 * copy bound to the restaurant and order. The creating request returns the plaintext, and so does a matching repeat
 * of it (same key and content), which is what makes a lost response recoverable: every successful response for one
 * order carries the same token, and nothing is minted or rotated on a repeat. The plaintext is opened only on that
 * path, is never logged, and is not returned by any other route. A repeat reports the order's current status; the
 * payment step must start a payment only for {@link OrderStatus#AWAITING_PAYMENT}.
 */
@Service
public class CheckoutService {

    private static final Logger LOG = LoggerFactory.getLogger(CheckoutService.class);
    // Versions 2 and 3 predate merchant promotions; 4 and 5 also cover the entered code, so the same key with a
    // different code is a different request. Version 6 adds the claim's discount preference, for the same reason.
    private static final String FINGERPRINT_VERSION_REGULAR = "quickdish-checkout-v4";
    private static final String FINGERPRINT_VERSION_CLAIM = "quickdish-checkout-v6";

    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderItemModifierRepository modifiers;
    private final OrderStatusEventRepository events;
    private final OrderPricingService pricing;
    private final PromotionApplicationService promotions;
    private final StatutoryDiscountService discounts;
    private final OrderNumbers numbers;
    private final OrderTokenSealer sealer;
    private final OrderableTableService tables;
    private final ProductStockService stock;
    private final PromotionReservationService reservations;
    private final StationQuery stations;
    private final OrderTicketService tickets;
    private final SettlementLedger settlements;
    private final ApplicationEventPublisher published;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final RandomGenerator random;

    @Autowired
    CheckoutService(OrderRepository orders, OrderItemRepository items, OrderItemModifierRepository modifiers,
            OrderStatusEventRepository events, OrderPricingService pricing, PromotionApplicationService promotions,
            StatutoryDiscountService discounts, OrderNumbers numbers, OrderTokenSealer sealer,
            OrderableTableService tables, ProductStockService stock, PromotionReservationService reservations,
            StationQuery stations, OrderTicketService tickets, SettlementLedger settlements,
            ApplicationEventPublisher published, JdbcClient jdbc, Clock clock) {
        this(orders, items, modifiers, events, pricing, promotions, discounts, numbers, sealer, tables, stock,
                reservations, stations, tickets, settlements, published, jdbc, clock, new SecureRandom());
    }

    /** For tests that need a scripted source of randomness. */
    CheckoutService(OrderRepository orders, OrderItemRepository items, OrderItemModifierRepository modifiers,
            OrderStatusEventRepository events, OrderPricingService pricing, PromotionApplicationService promotions,
            StatutoryDiscountService discounts, OrderNumbers numbers, OrderTokenSealer sealer,
            OrderableTableService tables, ProductStockService stock, PromotionReservationService reservations,
            StationQuery stations, OrderTicketService tickets, SettlementLedger settlements,
            ApplicationEventPublisher published, JdbcClient jdbc, Clock clock,
            RandomGenerator random) {
        this.settlements = settlements;
        this.stations = stations;
        this.tickets = tickets;
        this.reservations = reservations;
        this.published = published;
        this.orders = orders;
        this.items = items;
        this.modifiers = modifiers;
        this.events = events;
        this.pricing = pricing;
        this.promotions = promotions;
        this.discounts = discounts;
        this.numbers = numbers;
        this.sealer = sealer;
        this.tables = tables;
        this.stock = stock;
        this.jdbc = jdbc;
        this.clock = clock;
        this.random = random;
    }

    /**
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} for a missing key or an order that
     *         breaks a group's limits, {@code 404} when the table or its restaurant was switched off or the
     *         restaurant runs {@link OrderingMode#TABLE_TAB}, in which case a chair orders a round instead,
     *         {@code 409}
     *         when the key was used for a different request or the menu no longer matches the order
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PendingCheckout start(StartCheckoutCommand command) {
        Objects.requireNonNull(command, "command");
        TableResolution table = command.table();
        UUID key = requireClientRequestId(command.clientRequestId());
        TenantId tenant = table.tenantId();
        OrderChannel channel = command.channel();
        byte[] fingerprint = fingerprint(table.tableId(), table.chairId(), command.items(),
                command.statutoryClaim(), command.promoCode(), command.bundles(), channel);

        lockRequestKey(tenant, key);
        Optional<Order> earlier = orders.findByRestaurantIdAndClientRequestId(tenant.value(), key);
        if (earlier.isPresent()) {
            return replay(earlier.get(), fingerprint);
        }

        // A staff-entered order names a table (or the counter) and no chair, so it takes the chairless lock: the
        // same shared lock on the restaurant and the table, reading the same pause switch, ordering mode and
        // service-charge rate, with no chair to resolve.
        OrderableTable current = (channel.isStaffEntered()
                ? tables.lockForOrder(tenant, table.tableId())
                : tables.lockForOrder(table))
                .orElseThrow(OrderRules::tableUnavailable);
        if (current.orderingMode() == OrderingMode.TABLE_TAB && channel == OrderChannel.DINE_IN_STAFF) {
            // A dine-in order of its own beside an open tab is the case below, refused for a cashier in the words
            // a cashier can act on: the round path is where a table's food goes at a tab restaurant. Takeout is
            // never part of a table's bill, so it is accepted in either ordering mode.
            LOG.info("Staff order refused: this restaurant runs table tabs");
            throw OrderRules.staffOrderNotAvailable();
        }
        if (current.orderingMode() == OrderingMode.TABLE_TAB && channel == OrderChannel.DINE_IN_QR) {
            // A chair checkout and a tab do not coexist on one table: this order would carry its own payment and
            // its own receipt beside a bill whose amount due knows nothing about either, which is exactly the
            // money the no-overpayment rule could then not state. The mode is read from the restaurant row
            // lockForOrder already share-locked, so a mode that changed first is seen here. The answer is the
            // non-disclosing 404 the reverse case gives a tab request at a pay-per-order restaurant.
            LOG.info("Checkout refused: this restaurant runs table tabs");
            throw OrderRules.tableUnavailable();
        }
        if (!current.acceptingOrders()) {
            // The authoritative pause check: the restaurant row is share-locked by lockForOrder, so a pause that
            // committed first is seen here, and one attempted now waits for this transaction and applies to the
            // next order. It is deliberately after the replay branch: a client retrying a request whose response
            // it lost still gets its order back, and nothing new is created.
            LOG.info("Checkout refused: ordering is paused");
            throw OrderRules.orderingPaused(current.pauseNote());
        }
        Instant now = clock.instant();
        // A bundle's items are ordinary lines of the cart, appended after the diner's own, and priced with them.
        OrderBundles bundles = promotions.bundleCart(tenant, current.tableId(), command.items(),
                command.bundles(), now);
        PricedOrder cart = pricing.price(table, bundles.items());
        OrderPromotions applied = promotions.evaluate(tenant, current.tableId(), cart, command.promoCode(),
                bundles.instances(), now);
        // A reward item is a real line of the order: stored at catalog gross, with the campaign's own adjustment
        // on it, so the kitchen prepares it and the statutory layer works from its net amount like any other line.
        PricedOrder priced = cart.plus(applied.rewardPricedLines());
        // Every line of the final order, the diner's own and the ones a bundle or a Buy X Get Y campaign added,
        // takes its units off the products that track stock. It runs here, after the last line is known and before
        // anything of the order is written, so a sold-out refusal rolls back a transaction that holds nothing.
        stock.reserve(tenant, priced.lines().stream()
                .map(line -> new StockDemand(line.productId(), line.productName(), line.quantity()))
                .toList());
        LocalDate day = LocalDate.ofInstant(now, OrderNumbers.BUSINESS_ZONE);
        String orderNumber = numbers.next(tenant, day);
        UUID orderId = UUID.randomUUID();
        String token = OrderTokens.generate(random);

        // The rate comes from the restaurant row lockForOrder already share-locked, and is snapshotted onto the
        // order: a rate changed after this point never moves this diner's bill. A takeout sale snapshots zero
        // whatever the restaurant charges, because the charge pays for table service nobody performed, and this is
        // the one place the rate is written.
        int serviceChargeRate = channel.carriesServiceCharge() ? current.serviceChargeRateBasisPoints() : 0;
        Order order = orders.saveAndFlush(Order.pending(tenant, orderId, channel, command.createdByStaffId(),
                current.tableId(), current.tableLabel(),
                current.chairId(), current.chairLabel(), current.restaurantName(), orderNumber, day,
                priced.totalCentavos(), serviceChargeRate, key, fingerprint, OrderTokens.hash(token),
                sealer.seal(token, tenant, orderId), now));
        List<UUID> itemIds = storeSnapshots(tenant, orderId, priced, applied, bundles, cart.lines().size(), now);
        promotions.record(tenant, orderId, applied, itemIds, now);
        events.save(new OrderStatusEvent(tenant, orderId, 1, OrderStatus.AWAITING_PAYMENT, now));

        MerchantAdjustment merchant = MerchantAdjustment.fromGrossLines(applied.policyVersion(),
                applied.lineDiscountCentavos());
        CurrentCalculation currentCalculation;
        if (command.statutoryClaim() == null) {
            currentCalculation = discounts.createRegularCalculation(tenant, orderId, priced, merchant);
        } else {
            StartCheckoutCommand.StatutoryClaim requested = command.statutoryClaim();
            PendingClaim claim;
            try {
                claim = discounts.createPending(tenant, orderId,
                        new StatutoryDiscountService.ClaimEvidence(requested.type(), requested.preference(),
                                requested.customerName(), requested.idType(), requested.idReference(),
                                consentOf(requested, channel, command.createdByStaffId())));
            } catch (UnlawfulDiscountPreferenceException refused) {
                // The one lawful refusal of this request: the diner asked to keep the merchant promotion while it
                // costs them more than the statutory benefit. Only this type is caught. A wider catch would also
                // swallow requireOrder, required(...) and the CANCELLED precondition, turning a defect into a 422
                // naming an amount that was never computed; those still roll the checkout back and answer 500.
                LOG.info("Discount preference refused merchantPayableCentavos={} statutoryPayableCentavos={}",
                        refused.merchantPayableCentavos(), refused.statutoryPayableCentavos());
                throw new ApiProblemException(HttpStatus.UNPROCESSABLE_ENTITY,
                        ("Keeping today's deal would cost more than the discount this order qualifies for, "
                                + "which is PHP %s. Choose the statutory discount, or let us pick the better one.")
                                .formatted(pesos(refused.statutoryPayableCentavos())));
            }
            currentCalculation = new CurrentCalculation(claim.snapshotId(), claim.status(), true,
                    claim.calculation(), claim.selection());
        }

        long payable = currentCalculation.calculation().payableCentavos();
        // The same pure function the calculation path wrote the order's own column with, from the same two
        // inputs, so the response and the stored row agree by construction rather than by a second read.
        long serviceCharge = ServiceCharge.on(payable, serviceChargeRate);
        openSettlement(tenant, orderId, currentCalculation, Math.addExact(payable, serviceCharge), now);
        LOG.info("Pending order created orderNumber={} channel={} lines={} rewardLines={} "
                        + "merchantDiscountCentavos={} promotions={} codeOutcome={} totalCentavos={} "
                        + "serviceChargeCentavos={} claimStatus={}",
                orderNumber, channel, priced.lines().size(), applied.rewardLines().size(),
                applied.merchantDiscountCentavos(), applied.promotions().size(), applied.codeOutcome(), payable,
                serviceCharge, currentCalculation.claimStatus());
        return new PendingCheckout(order.getId(), tenant, order.getPublicId(), orderNumber, order.getStatus(),
                payable, serviceChargeRate, serviceCharge, token, false, currentCalculation.snapshotId(),
                currentCalculation.calculation(), currentCalculation.selection(),
                currentCalculation.claimStatus());
    }

    /**
     * Places one round of a table's tab. It is the checkout path with three differences, and no fourth:
     * <ol>
     *   <li>the order is created already {@link OrderStatus#NEW} with its tab and round number, so it reaches the
     *       kitchen board the moment it is placed and carries no payment of its own, and its destination tickets
     *       are opened here rather than by a payment release — or, when none of its lines needs one, it is
     *       completed here with no ticket at all;</li>
     *   <li>the merchant promotion holds it took are <strong>redeemed</strong> in this same transaction, because a
     *       hold lasts thirty minutes and the expiry pass asks the payment side about every lapsed one — a round
     *       with no payment row would read as closed and would hand a limited campaign's capacity back half an hour
     *       after the food was eaten, and would never be counted as a redemption;</li>
     *   <li>{@link OrderReleasedEvent} is published here rather than by a webhook, which is what puts the round on
     *       the board with no change to the kitchen at all.</li>
     * </ol>
     * Everything else — the request key, the replay, the pause check, the pricing, the promotions, the stock
     * reservation and the immutable line snapshots — is the unchanged order path.
     *
     * <p>It must run inside the tab's own transaction, so the tab that is opened or joined, the round and its
     * stock either all commit or none of them does.
     *
     * @param roundSequence this round's place on the tab, counted from one
     * @throws ApiProblemException the same refusals {@link #start} raises
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PlacedRound placeRound(StartCheckoutCommand command, UUID tabId, int roundSequence) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(tabId, "tabId");
        if (command.statutoryClaim() != null) {
            // A claim belongs to the share the claimant pays, not to a round several diners share: claiming at
            // round time would exempt the VAT of everyone who ate from it.
            throw OrderRules.invalid("A Senior Citizen or PWD claim is made when a share of the bill is paid.");
        }
        TableResolution table = command.table();
        UUID key = requireClientRequestId(command.clientRequestId());
        TenantId tenant = table.tenantId();
        OrderChannel channel = command.channel();
        // A diner's round writes exactly the bytes it always did, because its channel is DINE_IN_QR and the
        // digest only changes shape for a staff-entered one: a round placed before cashier entry existed still
        // replays rather than reading as a reused key. A cashier's round has no chair to write, so the channel
        // takes the chair's place — which is also what makes the same key with a different channel a different
        // request rather than a null-pointer.
        byte[] fingerprint = fingerprint(table.tableId(), table.chairId(), command.items(), null,
                command.promoCode(), command.bundles(), channel);

        lockRequestKey(tenant, key);
        Optional<Order> earlier = orders.findByRestaurantIdAndClientRequestId(tenant.value(), key);
        if (earlier.isPresent()) {
            return replayRound(tenant, earlier.get(), fingerprint, tabId);
        }

        // A cashier's round names a table and no chair, so it takes the chairless lock: the same shared lock on
        // the restaurant and the table, reading the same pause switch and ordering mode, with no chair to
        // resolve. A diner's round still resolves the chair their scene token names.
        OrderableTable current = (channel.isStaffEntered()
                ? tables.lockForOrder(tenant, table.tableId())
                : tables.lockForOrder(table))
                .orElseThrow(OrderRules::tableUnavailable);
        if (!current.acceptingOrders()) {
            LOG.info("Round refused: ordering is paused");
            throw OrderRules.orderingPaused(current.pauseNote());
        }
        Instant now = clock.instant();
        OrderBundles bundles = promotions.bundleCart(tenant, current.tableId(), command.items(),
                command.bundles(), now);
        PricedOrder cart = pricing.price(table, bundles.items());
        OrderPromotions applied = promotions.evaluate(tenant, current.tableId(), cart, command.promoCode(),
                bundles.instances(), now);
        PricedOrder priced = cart.plus(applied.rewardPricedLines());
        stock.reserve(tenant, priced.lines().stream()
                .map(line -> new StockDemand(line.productId(), line.productName(), line.quantity()))
                .toList());
        LocalDate day = LocalDate.ofInstant(now, OrderNumbers.BUSINESS_ZONE);
        String orderNumber = numbers.next(tenant, day);
        UUID orderId = UUID.randomUUID();
        String token = OrderTokens.generate(random);

        Order order = orders.saveAndFlush(Order.round(tenant, orderId, channel, command.createdByStaffId(),
                tabId, roundSequence, current.tableId(), current.tableLabel(), current.chairId(),
                current.chairLabel(), current.restaurantName(), orderNumber, day, priced.totalCentavos(), key,
                fingerprint, OrderTokens.hash(token), sealer.seal(token, tenant, orderId), now));
        List<UUID> itemIds = storeSnapshots(tenant, orderId, priced, applied, bundles, cart.lines().size(), now);
        promotions.record(tenant, orderId, applied, itemIds, now);
        events.save(new OrderStatusEvent(tenant, orderId, 1, OrderStatus.NEW, now));
        // The round is placed, so it is released: one ticket per destination its lines belong to. A round whose
        // every line needs no ticket has no work at all, so it is completed here rather than put on a board.
        boolean completedOnRelease = tickets.openTickets(tenant, orderId, now) == 0;
        if (completedOnRelease) {
            order.completeWithoutPreparation(now);
            orders.saveAndFlush(order);
            events.save(new OrderStatusEvent(tenant, orderId, 2, OrderStatus.COMPLETED, now));
        }

        MerchantAdjustment merchant = MerchantAdjustment.fromGrossLines(applied.policyVersion(),
                applied.lineDiscountCentavos());
        CurrentCalculation calculation = discounts.createRegularCalculation(tenant, orderId, priced, merchant);
        // The food is being cooked, so the capacity those campaigns were holding is really spent. A redeemed hold
        // is never due, which is how the expiry pass stops being able to reach a round at all.
        int redeemed = reservations.redeem(tenant, orderId, now);

        long net = calculation.calculation().payableCentavos();
        LOG.info("Tab round placed orderNumber={} channel={} roundSequence={} lines={} "
                        + "merchantDiscountCentavos={} redemptions={} netCentavos={}", orderNumber, channel,
                roundSequence, priced.lines().size(), applied.merchantDiscountCentavos(), redeemed, net);
        published.publishEvent(new OrderReleasedEvent(tenant, orderId, order.getPublicId(), orderNumber,
                order.getTableLabel(), order.getVersion(), now));
        if (completedOnRelease) {
            // Both events, and in this order: the round really was released, and its status really did change.
            published.publishEvent(new OrderStatusChangedEvent(tenant, orderId, orderNumber,
                    order.getTableLabel(), OrderStatus.COMPLETED, order.getVersion(), now));
        }
        return new PlacedRound(orderId, order.getPublicId(), orderNumber, roundSequence, order.getStatus(), now,
                net, false);
    }

    /**
     * A repeat of a round request returns the round it already placed. A key that named an order of another tab,
     * or an order that is no round at all, is a reused key: the diner would otherwise be shown someone else's food.
     */
    private PlacedRound replayRound(TenantId tenant, Order earlier, byte[] fingerprint, UUID tabId) {
        if (!MessageDigest.isEqual(earlier.getRequestFingerprint(), fingerprint)
                || !tabId.equals(earlier.getTabId())) {
            throw OrderRules.requestKeyReused();
        }
        LOG.info("Tab round replayed orderNumber={} status={}", earlier.getOrderNumber(), earlier.getStatus());
        return new PlacedRound(earlier.getId(), earlier.getPublicId(), earlier.getOrderNumber(),
                earlier.getTabRoundSequence(), earlier.getStatus(), earlier.getCreatedAt(),
                earlier.getStatus() == OrderStatus.CANCELLED ? 0 : earlier.getTotalCentavos(), true);
    }

    private PendingCheckout replay(Order earlier, byte[] fingerprint) {
        if (!MessageDigest.isEqual(earlier.getRequestFingerprint(), fingerprint)) {
            throw OrderRules.requestKeyReused();
        }
        if (earlier.getStatus() == OrderStatus.CANCELLED) {
            // A replay must not hand back an order the restaurant cancelled: the diner would be looking at a
            // dead order and its closed checkout session. A fresh request key starts a real order instead.
            LOG.info("Checkout replay refused: the order was cancelled orderNumber={}", earlier.getOrderNumber());
            throw OrderRules.orderCancelled();
        }
        String token = sealer.open(earlier.sealedAccessToken(), earlier.getAccessTokenHash(), earlier.tenantId(),
                earlier.getId());
        CurrentCalculation current = discounts.findCurrentCalculation(earlier.tenantId(), earlier.getId())
                .orElseGet(() -> legacyCalculation(earlier));
        LOG.info("Pending order replayed orderNumber={} status={} claimStatus={}", earlier.getOrderNumber(),
                earlier.getStatus(), current.claimStatus());
        long payable = current.calculation().payableCentavos();
        return new PendingCheckout(earlier.getId(), earlier.tenantId(), earlier.getPublicId(),
                earlier.getOrderNumber(), earlier.getStatus(), payable, earlier.getServiceChargeRateBp(),
                ServiceCharge.on(payable, earlier.getServiceChargeRateBp()), token, true,
                current.snapshotId(), current.calculation(), current.selection(), current.claimStatus());
    }

    private static CurrentCalculation legacyCalculation(Order order) {
        long total = order.getTotalCentavos();
        return new CurrentCalculation(null, null, false,
                new StatutoryCalculation(total, 0, 0, 0, 0, total, total), null);
    }

    /** Rehydrates an existing token-authorized order for a later payment-start request. */
    @Transactional(readOnly = true)
    public Optional<PendingCheckout> resume(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return orders.findByIdAndRestaurantId(orderId, tenant.value()).map(order -> {
            String token = sealer.open(order.sealedAccessToken(), order.getAccessTokenHash(), tenant, orderId);
            CurrentCalculation current = discounts.findCurrentCalculation(tenant, orderId)
                    .orElseGet(() -> legacyCalculation(order));
            long payable = current.calculation().payableCentavos();
            return new PendingCheckout(orderId, tenant, order.getPublicId(), order.getOrderNumber(),
                    order.getStatus(), payable, order.getServiceChargeRateBp(),
                    ServiceCharge.on(payable, order.getServiceChargeRateBp()), token, true,
                    current.snapshotId(), current.calculation(), current.selection(), current.claimStatus());
        });
    }

    /**
     * Stores the line snapshots with the merchant discount each line received, and returns their identifiers in
     * line position order so the promotion adjustments can point at them. The lines from {@code cartLineCount}
     * onwards are the reward items a promotion added, and each one keeps the campaign that gave it.
     */
    private List<UUID> storeSnapshots(TenantId tenant, UUID orderId, PricedOrder priced, OrderPromotions applied,
            OrderBundles bundles, int cartLineCount, Instant now) {
        List<UUID> itemIds = new ArrayList<>(priced.lines().size());
        // Where each line goes, read once for the whole order through the kitchen's own port, and then frozen on
        // the lines. A reward or bundle line routes by its own product, exactly like a line the customer chose.
        Map<UUID, Routing> routing = stations.routingForProducts(tenant,
                priced.lines().stream().map(PricedLine::productId).distinct().toList());
        int position = 0;
        for (PricedLine line : priced.lines()) {
            Routing route = routing.getOrDefault(line.productId(), Routing.KITCHEN_TICKET);
            PromotionApplicationService.RewardOrderLine reward = position < cartLineCount ? null
                    : applied.rewardLines().get(position - cartLineCount);
            BundleInstance bundle = bundles.bundleOf(position);
            // Flushed, because a tab round opens its destination tickets from these rows with its own SQL in this
            // same transaction, and an unflushed line would read as an order with nothing to cook.
            OrderItem item = items.saveAndFlush(new OrderItem(tenant, orderId, position, line.productId(),
                    line.productName(), line.unitPriceCentavos(), line.taxTreatment(),
                    line.statutoryDiscountEligible(), line.quantity(), line.note(),
                    line.lineTotalCentavos(),
                    reward == null ? OrderItemSource.CUSTOMER : OrderItemSource.PROMOTION_REWARD,
                    applied.lineDiscountCentavos(position),
                    reward == null ? null : reward.promotionId(),
                    reward == null ? null : reward.promotionName(),
                    bundle == null ? null : bundle.bundleInstanceId(),
                    bundle == null ? null : bundle.promotionId(),
                    bundle == null ? null : bundle.promotionName(),
                    route.destination(), route.stationId(), route.stationName(), now));
            itemIds.add(item.getId());
            position++;
            int modifierPosition = 0;
            for (PricedModifier modifier : line.modifiers()) {
                modifiers.save(new OrderItemModifier(tenant, orderId, item.getId(), modifierPosition++,
                        modifier.groupId(), modifier.groupName(), modifier.optionId(), modifier.optionName(),
                        modifier.priceDeltaCentavos(), now));
            }
        }
        return itemIds;
    }

    private static UUID requireClientRequestId(UUID key) {
        if (key == null) {
            throw OrderRules.invalid("clientRequestId is required and must be a UUID.");
        }
        return key;
    }

    /** Serialises requests that share a restaurant and key until the transaction ends. */
    private void lockRequestKey(TenantId tenant, UUID key) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                .param("lockKey", "checkout:" + tenant.value() + ":" + key)
                .query().listOfRows();
    }

    /**
     * SHA-256 of what the request asks for: the table and every line's product, quantity, trimmed note and option
     * set. Each field is length-prefixed, so no value can imitate another, and a line's options are sorted, so the
     * order the client listed them in does not matter. It deliberately contains no price: prices are the server's.
     */
    static byte[] fingerprint(UUID tableId, UUID chairId, CheckoutItems items) {
        return fingerprint(tableId, chairId, items, null, null, List.of());
    }

    static byte[] fingerprint(UUID tableId, UUID chairId, CheckoutItems items,
            StartCheckoutCommand.StatutoryClaim claim) {
        return fingerprint(tableId, chairId, items, claim, null, List.of());
    }

    static byte[] fingerprint(UUID tableId, UUID chairId, CheckoutItems items,
            StartCheckoutCommand.StatutoryClaim claim, String normalizedPromoCode) {
        return fingerprint(tableId, chairId, items, claim, normalizedPromoCode, List.of());
    }

    /** @param items the lines the diner chose themselves, or null when their whole order is bundles */
    static byte[] fingerprint(UUID tableId, UUID chairId, CheckoutItems items,
            StartCheckoutCommand.StatutoryClaim claim, String normalizedPromoCode,
            List<BundleSelection> bundles) {
        return fingerprint(tableId, chairId, items, claim, normalizedPromoCode, bundles, OrderChannel.DINE_IN_QR);
    }

    /**
     * The same digest with the channel on it. A staff-entered order has no chair and its channel is part of what
     * was asked for, so the same key with another channel is a different request. A diner's order writes exactly
     * the bytes it always did: its chair is never null and its channel adds nothing.
     *
     * @param items the lines the diner chose themselves, or null when their whole order is bundles
     */
    static byte[] fingerprint(UUID tableId, UUID chairId, CheckoutItems items,
            StartCheckoutCommand.StatutoryClaim claim, String normalizedPromoCode,
            List<BundleSelection> bundles, OrderChannel channel) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF(claim == null ? FINGERPRINT_VERSION_REGULAR : FINGERPRINT_VERSION_CLAIM);
            out.writeUTF(tableId.toString());
            if (channel.isStaffEntered()) {
                out.writeUTF("");
                out.writeUTF(channel.name());
            } else {
                out.writeUTF(Objects.requireNonNull(chairId, "chairId").toString());
            }
            List<Line> chosen = items == null ? List.of() : items.lines();
            out.writeInt(chosen.size());
            for (Line line : chosen) {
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
            out.writeUTF(normalizedPromoCode == null ? "" : normalizedPromoCode);
            writeBundles(out, bundles);
            if (claim != null) {
                out.writeUTF(claim.type().name());
                // The preference is part of what was requested, so the same key with a different preference is a
                // different request and answers 409, as every other content change does.
                out.writeUTF(claim.preference().name());
                out.writeUTF(claim.customerName());
                out.writeUTF(claim.idType());
                out.writeUTF(claim.idReference());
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

    /**
     * Whole centavos as pesos, for the one problem detail that names an amount. Exact: an integer count of
     * centavos moved two places is never rounded, so this introduces no rounding point.
     */
    /**
     * Records what this new bill owes, in the transaction that created it, so every tender against it is measured
     * against one frozen figure rather than against a calculation that could be re-derived differently later.
     *
     * <p>An order whose statutory claim is still waiting for verification is deliberately left without a
     * settlement row: its amount due is not final until the claim is decided, and freezing the provisional figure
     * here would cap or refuse a tender against an amount nobody will ever be charged. Such a bill gets its row at
     * its first tender, when the decided amount is the only one there is.
     */
    private void openSettlement(TenantId tenant, UUID orderId, CurrentCalculation calculation,
            long amountDueCentavos, Instant now) {
        if (calculation.claimStatus() == StatutoryClaimStatus.PENDING) {
            return;
        }
        settlements.openForOrder(tenant, orderId, amountDueCentavos, now);
    }

    private static String pesos(long centavos) {
        return BigDecimal.valueOf(centavos).movePointLeft(2).toPlainString();
    }

    /**
     * The claim's acknowledgement with the channel this server derived, never the one a body claimed.
     *
     * <p>A staff-entered order records {@code COUNTER_STAFF} and names the cashier, because the attestation is
     * theirs: they showed the notice to the person whose card they were already checking. Anything else is the
     * diner's own tick on their own device, and names nobody. Deriving it rather than trusting a field is what
     * makes the register's answer to "was this the diner or the counter" worth reading at all.
     *
     * <p>A {@code null} consent travels through as null: whether an unacknowledged claim is accepted as
     * pre-program or refused is the restaurant's consent cutoff to decide, and that decision lives in one place.
     */
    private static StatutoryDiscountService.ClaimConsent consentOf(StartCheckoutCommand.StatutoryClaim claim,
            OrderChannel channel, UUID createdByStaffId) {
        StartCheckoutCommand.ClaimConsent consent = claim.consent();
        if (consent == null) {
            return null;
        }
        boolean counter = channel.isStaffEntered();
        return new StatutoryDiscountService.ClaimConsent(consent.noticeVersion(), consent.acknowledged(),
                counter ? ClaimConsentChannel.COUNTER_STAFF : ClaimConsentChannel.DINER_DEVICE,
                counter ? createdByStaffId : null);
    }

    /**
     * The bundles of the request, in the order they were sent and with each group's items as chosen. Two orders
     * that differ only in a bundle, its revision or one chosen item are different requests, so a repeat with the
     * same key and another bundle is refused instead of returning the first order.
     */
    private static void writeBundles(DataOutputStream out, List<BundleSelection> bundles) throws IOException {
        out.writeInt(bundles.size());
        for (BundleSelection bundle : bundles) {
            out.writeUTF(bundle.promotionId().toString());
            out.writeInt(bundle.revisionNumber());
            out.writeInt(bundle.groups().size());
            for (BundleSelection.GroupSelection group : bundle.groups()) {
                out.writeInt(group.groupPosition());
                out.writeInt(group.items().size());
                for (BundleSelection.ItemSelection item : group.items()) {
                    out.writeUTF(String.valueOf(item.productId()));
                    out.writeInt(item.quantity());
                    byte[] note = (item.note() == null ? "" : item.note().strip())
                            .getBytes(StandardCharsets.UTF_8);
                    out.writeInt(note.length);
                    out.write(note);
                    List<UUID> options = item.modifierOptionIds().stream()
                            .sorted(Comparator.comparing(String::valueOf)).toList();
                    out.writeInt(options.size());
                    for (UUID option : options) {
                        out.writeUTF(String.valueOf(option));
                    }
                }
            }
        }
    }
}
