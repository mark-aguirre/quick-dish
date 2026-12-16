package ph.quickdish.api.tab;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.payment.PaymentExpiryService;

/**
 * Notices tabs that have sat untouched and flags them. It flags; it never voids and never releases stock.
 *
 * <p>That is the whole of the policy, and it is deliberate. The food on an abandoned tab was cooked and served, so
 * the money is owed and the units are consumed: releasing them would invent dishes the restaurant does not have,
 * and the shelf count would disagree with the kitchen. A walkout is also a business event with a name and a number
 * rather than a timeout, and only a person can tell it from a long dinner — a sweep that voided at four hours
 * would silently forgive a walkout and just as silently cancel a wedding party at four hours and one minute.
 *
 * <p>So each pass does two things to a tab it finds: it sets {@code flagged_at}, which puts the tab in front of a
 * member of staff, and it expires the hosted session of every share that is still waiting for a payer, so nobody
 * can pay a bill the restaurant is about to close. Staff then close it with a reason, which is what writes the
 * unpaid amount into the reports. Any activity on the tab clears the flag.
 *
 * <p>Each pass is bounded and never throws, so the timer keeps running. It reads across restaurants because it
 * serves all of them; every row it writes is addressed by its own restaurant id and id.
 */
@Component
@EnableConfigurationProperties(TabProperties.class)
class TabSweepJob {

    private static final Logger LOG = LoggerFactory.getLogger(TabSweepJob.class);

    /** What one pass did. */
    record Summary(int flagged, int sessionsExpired) {
    }

    private final TabRepository tabs;
    private final TabShareRepository shares;
    private final TabStore store;
    private final PaymentExpiryService expiry;
    private final TabProperties properties;
    private final TransactionTemplate transaction;
    private final Clock clock;

    TabSweepJob(TabRepository tabs, TabShareRepository shares, TabStore store, PaymentExpiryService expiry,
            TabProperties properties, PlatformTransactionManager transactionManager, Clock clock) {
        this.tabs = tabs;
        this.shares = shares;
        this.store = store;
        this.expiry = expiry;
        this.properties = properties;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** The timer. Never throws, so one bad tab cannot stop the pass from running again. */
    @Scheduled(fixedDelayString = "${quickdish.tabs.interval:PT15M}",
            initialDelayString = "${quickdish.tabs.initial-delay:PT2M}")
    void run() {
        try {
            sweep(clock.instant());
        } catch (RuntimeException e) {
            LOG.error("The tab sweep failed errorType={}", e.getClass().getSimpleName());
        }
    }

    /** One bounded pass as of {@code now}. */
    Summary sweep(Instant now) {
        List<UUID> idle = store.tabsIdleSince(now.minus(properties.abandonAfter()), properties.batchSize());
        int flagged = 0;
        int expired = 0;
        for (UUID tabId : idle) {
            TenantId tenant = store.tenantOfTab(tabId).orElse(null);
            if (tenant == null) {
                continue;
            }
            try {
                // The provider calls happen with no transaction open, before the flag, so a provider that is slow
                // or unreachable leaves the tab unflagged and the next pass tries again.
                expired += expireWaitingShares(tenant, tabId);
                flagged += flag(tenant, tabId, now) ? 1 : 0;
            } catch (RuntimeException e) {
                LOG.warn("A tab could not be swept errorType={}", e.getClass().getSimpleName());
            }
        }
        if (flagged > 0) {
            LOG.info("Tabs flagged as possibly abandoned flagged={} sessionsExpired={}", flagged, expired);
        }
        return new Summary(flagged, expired);
    }

    private int expireWaitingShares(TenantId tenant, UUID tabId) {
        List<UUID> waiting = transaction.execute(status ->
                shares.findByRestaurantIdAndTabIdOrderByShareIndexAsc(tenant.value(), tabId).stream()
                        .filter(share -> share.getStatus() == TabShareStatus.PAYING)
                        .map(TabShare::getId)
                        .toList());
        int expired = 0;
        for (UUID shareId : waiting == null ? List.<UUID>of() : waiting) {
            if (expiry.expireUnpaidShareCheckout(tenant, shareId) == PaymentExpiryService.Outcome.CLOSED) {
                expired++;
            }
        }
        return expired;
    }

    /**
     * Sets the flag, under the tab's own lock and only while it is still unflagged and not closed: activity
     * between the read and the write clears the flag again, and a tab staff have already closed is left alone.
     */
    private boolean flag(TenantId tenant, UUID tabId, Instant now) {
        return Boolean.TRUE.equals(transaction.execute(status -> tabs
                .lockByRestaurantIdAndId(tenant.value(), tabId)
                .filter(tab -> tab.getStatus().isLive() && tab.getFlaggedAt() == null)
                .map(tab -> {
                    tab.flag(now);
                    tabs.saveAndFlush(tab);
                    return true;
                })
                .orElse(false)));
    }
}
