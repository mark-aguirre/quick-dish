package ph.quickdish.api.tab;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.diningtable.OrderableTableService;
import ph.quickdish.api.diningtable.OrderableTableService.OrderableTable;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.tenant.OrderingMode;

/**
 * Opening or joining a table's tab, reading it, and the four things a member of staff may do to one.
 *
 * <p>A table has at most one tab that is not closed, which the opening decision takes under that tab's row lock and
 * a partial unique index enforces for every future writer. Joining is the same call as opening: the first diner of
 * a table opens its tab and every later diner of the same table joins that one, so a repeated request is always
 * safe and always returns the same tab and the same token.
 *
 * <p>Physical presence at the table is the authorisation model, exactly as it is for ordering: a valid scene token
 * for a chair of that table is the capability that mints the tab token. The tab token is then the same shape as the
 * order access token, with the same sealing, the same non-logging rule and the same discipline that every failure
 * answers {@code 404}.
 */
@Service
public class TabService {

    private static final Logger LOG = LoggerFactory.getLogger(TabService.class);

    private final TabRepository tabs;
    private final TabSplitRepository splits;
    private final TabShareRepository shares;
    private final TabStore store;
    private final TabShareViews shareViews;
    private final TabNumbers numbers;
    private final TabTokenSealer sealer;
    private final OrderableTableService tables;
    private final Clock clock;
    private final RandomGenerator random;

    @Autowired
    TabService(TabRepository tabs, TabSplitRepository splits, TabShareRepository shares, TabStore store,
            TabShareViews shareViews, TabNumbers numbers, TabTokenSealer sealer, OrderableTableService tables,
            Clock clock) {
        this(tabs, splits, shares, store, shareViews, numbers, sealer, tables, clock, new SecureRandom());
    }

    /** For tests that need a scripted source of randomness. */
    TabService(TabRepository tabs, TabSplitRepository splits, TabShareRepository shares, TabStore store,
            TabShareViews shareViews, TabNumbers numbers, TabTokenSealer sealer, OrderableTableService tables,
            Clock clock, RandomGenerator random) {
        this.tabs = tabs;
        this.splits = splits;
        this.shares = shares;
        this.store = store;
        this.shareViews = shareViews;
        this.numbers = numbers;
        this.sealer = sealer;
        this.tables = tables;
        this.clock = clock;
        this.random = random;
    }

    /** The tab a diner holds, with the plaintext token only on the one route that mints or returns it. */
    public record Opened(UUID tabId, TenantId tenantId, String tabToken) {
    }

    /**
     * Opens this table's tab, or joins the one already open.
     *
     * <p>It must run inside the caller's transaction, so a tab opened by a first round and that round either both
     * commit or neither does. The restaurant row is share-locked by {@code lockForOrder}, so the pause switch, the
     * service-charge rate and the payment model are all read from one consistent row and the rate and mode the
     * diners sat down under are what the tab snapshots.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the table, the chair or the
     *         restaurant is unusable, or the restaurant runs no tabs at all; {@code 423} when ordering is paused
     *         and the tab would have to be opened
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Opened openOrJoin(TableResolution table) {
        Objects.requireNonNull(table, "table");
        return openOrJoin(tables.lockForOrder(table).orElseThrow(TabRules::notFound));
    }

    /**
     * Opens this table's tab, or joins the one already open, for a member of staff who named the table itself.
     *
     * <p>It is the same decision {@link #openOrJoin} takes and deliberately the same body: the same
     * {@code TABLE_TAB} check, the same join-before-pause ordering, the same tab number, token and service-charge
     * snapshot. Only the way the table is resolved differs — a cashier holds no scene token and names no chair, so
     * the table is locked by its id rather than through a chair's resolution.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the table or the restaurant is
     *         unusable, or the restaurant runs no tabs at all; {@code 423} when ordering is paused and the tab
     *         would have to be opened
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Opened openOrJoinForStaff(TenantId tenant, UUID tableId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tableId, "tableId");
        return openOrJoin(tables.lockForOrder(tenant, tableId).orElseThrow(TabRules::notFound));
    }

    private Opened openOrJoin(OrderableTable current) {
        if (current.orderingMode() != OrderingMode.TABLE_TAB) {
            // The route does not exist for a restaurant that runs pay-per-order, so it answers exactly what an
            // unusable scene token answers and discloses nothing about the restaurant's settings.
            LOG.info("A tab was asked for a restaurant that runs pay-per-order");
            throw TabRules.notFound();
        }
        TenantId tenant = current.tenantId();
        Optional<Tab> live = tabs.lockLiveByRestaurantIdAndTableId(tenant.value(), current.tableId());
        if (live.isPresent()) {
            Tab joined = live.get();
            return new Opened(joined.getId(), tenant, sealer.open(joined.sealedAccessToken(),
                    joined.getAccessTokenHash(), tenant, joined.getId()));
        }
        if (!current.acceptingOrders()) {
            // Deliberately after the join branch: a diner whose table already has a tab can still read and settle
            // it while the kitchen catches up. Only opening a new one is refused.
            LOG.info("Tab refused: ordering is paused");
            throw ph.quickdish.api.tenant.OrderingAvailability.paused(current.pauseNote());
        }
        Instant now = clock.instant();
        LocalDate day = LocalDate.ofInstant(now, TabNumbers.BUSINESS_ZONE);
        UUID tabId = UUID.randomUUID();
        String token = TabTokens.generate(random);
        Tab opened = tabs.saveAndFlush(Tab.open(tenant, tabId, current.tableId(), current.tableLabel(),
                current.restaurantName(), day, numbers.next(tenant, day),
                current.serviceChargeRateBasisPoints(), TabTokens.hash(token),
                sealer.seal(token, tenant, tabId), now));
        LOG.info("Tab opened tabNumber={} serviceChargeRateBasisPoints={}", opened.getTabNumber(),
                opened.getServiceChargeRateBp());
        return new Opened(tabId, tenant, token);
    }

    /**
     * Opens or joins the tab and reads it back, in one transaction of its own. The route needs this rather than
     * {@link #openOrJoin}, which is {@code MANDATORY} because a round opens its tab inside the round's own
     * transaction: a tab opened by this call and the token it returns must commit together, and a controller holds
     * no transaction.
     */
    @Transactional
    public TabViews.TabSession openSession(TableResolution table) {
        Opened opened = openOrJoin(table);
        Tab tab = tabs.findByRestaurantIdAndId(opened.tenantId().value(), opened.tabId())
                .orElseThrow(() -> new IllegalStateException("A just-opened tab cannot be read"));
        return new TabViews.TabSession(opened.tabToken(), view(opened.tenantId(), tab));
    }

    /** The pair (public id, token) is the only way into a tab, exactly as it is for order status. */
    @Transactional(readOnly = true)
    public Optional<TabStore.AuthorizedTab> authorize(String publicId, String token) {
        return store.authorize(publicId, token);
    }

    /**
     * The tab a token names, with no public id to match it against. The round route needs it because a round is
     * addressed by the chair's scene token and the tab token only says which bill to add it to.
     */
    @Transactional(readOnly = true)
    public Optional<TabStore.AuthorizedTab> authorizeByToken(String token) {
        return store.authorizeByToken(token);
    }

    /** The tab one share belongs to, which is how a diner's routes refuse another table's share. */
    @Transactional(readOnly = true)
    public Optional<UUID> shareOf(TenantId tenant, UUID shareId) {
        return shares.findByRestaurantIdAndId(tenant.value(), shareId).map(TabShare::getTabId);
    }

    /** One read returns the whole tab, which is why this feature adds no streaming surface of its own. */
    @Transactional(readOnly = true)
    public TabViews.Tab read(TenantId tenant, UUID tabId) {
        Tab tab = tabs.findByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound);
        return view(tenant, tab);
    }

    /** The tab as the diners see it, with its rounds and the live plan when it has one. */
    @Transactional(readOnly = true)
    public TabViews.Tab view(TenantId tenant, Tab tab) {
        List<TabStore.Round> rounds = store.rounds(tenant, tab.getId());
        List<TabViews.Round> roundViews = new ArrayList<>(rounds.size());
        long gross = 0;
        long merchantDiscount = 0;
        for (TabStore.Round round : rounds) {
            roundViews.add(new TabViews.Round(round.publicId(), round.roundSequence(), round.placedAt(),
                    round.status(), round.chairLabel(), store.roundItems(tenant, round.orderId()),
                    round.netCentavos()));
        }
        for (TabStore.RoundLine line : store.liveRoundLines(tenant, tab.getId())) {
            gross = Math.addExact(gross, line.lineTotalCentavos());
            merchantDiscount = Math.addExact(merchantDiscount, line.merchantDiscountCentavos());
        }
        TabViews.Split split = splits.findLiveByRestaurantIdAndTabId(tenant.value(), tab.getId())
                .map(live -> shareViews.split(tenant, live))
                .orElse(null);
        long payable = split == null ? Math.subtractExact(gross, merchantDiscount)
                : Math.subtractExact(tab.getAmountDueCentavos(), serviceChargeOf(split));
        long serviceCharge = split == null
                ? Math.subtractExact(tab.getAmountDueCentavos(), payable)
                : serviceChargeOf(split);
        return new TabViews.Tab(tab.getPublicId(), tab.getTabNumber(), tab.getTableLabel(), tab.getStatus(),
                tab.getCreatedAt(), List.copyOf(roundViews), gross, merchantDiscount, payable,
                tab.getServiceChargeRateBp(), serviceCharge, tab.getAmountDueCentavos(), tab.getPaidCentavos(),
                split);
    }

    /** The tab a diner's token names, for the routes that have already proved the pair. */
    @Transactional(propagation = Propagation.MANDATORY)
    Tab locked(TenantId tenant, UUID tabId) {
        return tabs.lockByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound);
    }

    /**
     * The running total of an open tab, recomputed from its live rounds. Called by the round path once the round
     * is stored, so the figure the diner's page shows is the one the rounds add up to.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void recomputeRunningTotal(TenantId tenant, Tab tab) {
        long net = store.liveRoundNet(tenant, tab.getId());
        tab.recordRunningTotal(TabMoney.runningAmountDue(net, tab.getServiceChargeRateBp()), clock.instant());
        tabs.saveAndFlush(tab);
    }

    private static long serviceChargeOf(TabViews.Split split) {
        long charge = 0;
        for (TabViews.Share share : split.shares()) {
            charge = Math.addExact(charge, share.serviceChargeCentavos());
        }
        return charge;
    }
}
