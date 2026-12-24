package ph.quickdish.api.tab;

import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.ordering.PlacedRound;
import ph.quickdish.api.ordering.StartCheckoutCommand;

/**
 * Placing one round of food and drink on a table's tab.
 *
 * <p>It is one transaction, which is the point: the tab that is opened or joined, the round's order and line
 * snapshots, its stock reservation, its promotion redemptions and the tab's new running total either all commit or
 * none of them does. A sold-out dish or a paused restaurant therefore leaves the tab exactly as it was, with no
 * half-placed round and no number consumed.
 *
 * <p>The first round of a table may arrive with no tab token at all and opens the tab itself; every later round
 * carries the token the first one returned. The round reaches the kitchen board the moment it is placed, because
 * {@code ordering} creates it {@code NEW} and publishes the same event a verified webhook publishes today.
 */
@Service
public class TabRoundService {

    private static final Logger LOG = LoggerFactory.getLogger(TabRoundService.class);

    private final TabService tabs;
    private final TabStore store;
    private final CheckoutService checkouts;

    TabRoundService(TabService tabs, TabStore store, CheckoutService checkouts) {
        this.tabs = tabs;
        this.store = store;
        this.checkouts = checkouts;
    }

    /** The round, the tab it joined, and the token that reads that tab. */
    public record Placed(PlacedRound round, UUID tabId, TenantId tenantId, String tabToken) {
    }

    /**
     * @param expectedTabId the tab the caller's token named, or null on a first round that carries none. A token
     *        for another table's tab is refused rather than quietly ignored: the diner would otherwise be adding
     *        food to a bill they are not sitting at
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when the table or the restaurant is
     *         unusable or runs no tabs, {@code 409 tab-settling} or {@code tab-closed} when the bill is not taking
     *         rounds, {@code 409 product-sold-out} for a dish that ran out, {@code 423} when ordering is paused
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Placed addRound(TableResolution table, UUID expectedTabId, StartCheckoutCommand command) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(command, "command");
        TabService.Opened opened = tabs.openOrJoin(table);
        if (expectedTabId != null && !expectedTabId.equals(opened.tabId())) {
            LOG.info("A round was refused: its tab token names another table's bill");
            throw TabRules.notFound();
        }
        TenantId tenant = opened.tenantId();
        Tab tab = tabs.locked(tenant, opened.tabId());
        switch (tab.getStatus()) {
            case SETTLING -> throw TabRules.tabSettling();
            case CLOSED -> throw TabRules.tabClosed();
            case OPEN -> {
                // Continue below.
            }
        }
        PlacedRound round = checkouts.placeRound(command, tab.getId(),
                store.nextRoundSequence(tenant, tab.getId()));
        tabs.recomputeRunningTotal(tenant, tab);
        LOG.info("Round added to a tab tabNumber={} roundSequence={} replayed={}", tab.getTabNumber(),
                round.roundSequence(), round.replayed());
        return new Placed(round, tab.getId(), tenant, opened.tabToken());
    }

    /**
     * Places one round a member of staff keyed, on the tab they named.
     *
     * <p>It never opens a tab. The console opens or joins one by its own route and then addresses this one by the
     * tab's id, so a round sent to a tab that has since closed is refused rather than quietly starting a second
     * bill for that table. Everything else is {@link #addRound}: the same transaction, the same
     * {@code SETTLING}/{@code CLOSED} refusals, the same {@code CheckoutService.placeRound} pricing, stock,
     * tickets and {@code NEW} status, and the same running total.
     *
     * <p>The answer carries no tab token: the console reads a tab with the staff member's own session.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when this restaurant has no such tab or
     *         its table is unusable, {@code 409 tab-settling} or {@code tab-closed} when the bill is not taking
     *         rounds, {@code 409 product-sold-out} for a dish that ran out, {@code 423} when ordering is paused
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Placed addStaffRound(TenantId tenant, UUID tabId, StartCheckoutCommand command) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tabId, "tabId");
        Objects.requireNonNull(command, "command");
        Tab tab = tabs.locked(tenant, tabId);
        // A repeat of a round this key already placed is answered whatever the tab has become, because it creates
        // nothing; only a new round needs an open tab. The repeat still goes through the order path, which hands
        // back the same round for the same food and refuses the same key with different food.
        if (!store.hasRoundForRequestKey(tenant, tabId, command.clientRequestId())) {
            switch (tab.getStatus()) {
                case SETTLING -> throw TabRules.tabSettling();
                case CLOSED -> throw TabRules.tabClosed();
                case OPEN -> {
                    // Continue below.
                }
            }
        }
        PlacedRound round = checkouts.placeRound(command, tab.getId(),
                store.nextRoundSequence(tenant, tab.getId()));
        tabs.recomputeRunningTotal(tenant, tab);
        LOG.info("Round added to a tab by staff tabNumber={} roundSequence={} replayed={}", tab.getTabNumber(),
                round.roundSequence(), round.replayed());
        return new Placed(round, tab.getId(), tenant, null);
    }
}
