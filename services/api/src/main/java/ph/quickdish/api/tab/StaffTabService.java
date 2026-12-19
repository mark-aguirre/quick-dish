package ph.quickdish.api.tab;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.diningtable.TableDirectory;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.identity.OverrideService;
import ph.quickdish.api.identity.StaffPermission;
import ph.quickdish.api.ordering.OrderAmendment;
import ph.quickdish.api.payment.OrderRefundQuery;
import ph.quickdish.api.payment.PaymentExpiryService;
import ph.quickdish.api.receipt.ReceiptService;
import ph.quickdish.api.tab.TabRequests.CloseTabRequest;
import ph.quickdish.api.tab.TabRequests.MoveTabRequest;
import ph.quickdish.api.tab.TabRequests.VoidShareRequest;

/**
 * What a restaurant administrator may do to a tab: list them, read one, close it, move it and void one unpaid
 * share of it. Kitchen staff have no access at all, not even read.
 *
 * <p>Closing is reachable from {@code OPEN} and from {@code SETTLING}, because the partly-paid walkout is the
 * common case rather than an edge one: one diner of four pays and the other three leave. If closing were reachable
 * from {@code OPEN} only, that tab would have no exit at all — a settling tab refuses rounds, its plan cannot be
 * cancelled once a share is paying, and the sweep only sets a flag.
 *
 * <p>An abandoned tab is flagged, never voided, and releases no stock: the food was cooked and served, so the
 * money is owed and the units are consumed. Only a person can tell a walkout from a long dinner, and this is how
 * that person finishes it.
 *
 * <p>Every write carries a {@code clientRequestId} that is stored and unique per restaurant, so a repeat with the
 * same content answers the current state and writes nothing, and a repeat with different content is refused. The
 * uniqueness is the database's, so a replay arriving while the first call is still in flight blocks on the key and
 * then reads the committed state rather than racing it.
 */
@Service
public class StaffTabService {

    private static final Logger LOG = LoggerFactory.getLogger(StaffTabService.class);
    private static final String CURRENCY = "PHP";

    private final TabRepository tabs;
    private final TabSplitRepository splits;
    private final TabShareRepository shares;
    private final TabStaffActionRepository actions;
    private final TabStore store;
    private final TabShareViews shareViews;
    private final TabSplitService plans;
    private final OrderAmendment orders;
    private final PaymentExpiryService expiry;
    private final OrderRefundQuery refunds;
    private final ReceiptService receipts;
    private final TableDirectory tables;
    private final OverrideService overrides;
    private final AuditTrail audit;
    private final TransactionTemplate transaction;
    private final Clock clock;

    StaffTabService(TabRepository tabs, TabSplitRepository splits, TabShareRepository shares,
            TabStaffActionRepository actions, TabStore store, TabShareViews shareViews, TabSplitService plans,
            OrderAmendment orders, PaymentExpiryService expiry, OrderRefundQuery refunds, ReceiptService receipts,
            TableDirectory tables, OverrideService overrides, AuditTrail audit,
            PlatformTransactionManager transactionManager, Clock clock) {
        this.tabs = tabs;
        this.splits = splits;
        this.shares = shares;
        this.actions = actions;
        this.store = store;
        this.shareViews = shareViews;
        this.plans = plans;
        this.orders = orders;
        this.expiry = expiry;
        this.refunds = refunds;
        this.receipts = receipts;
        this.tables = tables;
        this.overrides = overrides;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** One page of tabs, newest first. An absent status filter lists the open and settling ones. */
    @PreAuthorize("hasAuthority('PERM_TAB_READ')")
    public TabViews.StaffTabPage list(TabStatus status, int page, int size) {
        TenantId tenant = TenantContext.requireTenantId();
        long total = store.countTabs(tenant, status);
        List<TabViews.StaffTabSummary> items = store.listTabs(tenant, status, page, size).stream()
                .map(StaffTabService::summary)
                .toList();
        int pages = size <= 0 ? 0 : (int) ((total + size - 1) / size);
        return new TabViews.StaffTabPage(items, page, size, total, pages);
    }

    /** One tab with its rounds, its shares and the refunds recorded against each paid one. */
    @PreAuthorize("hasAuthority('PERM_TAB_READ')")
    public TabViews.StaffTabDetail read(UUID tabId) {
        TenantId tenant = TenantContext.requireTenantId();
        return transaction.execute(status -> detail(tenant, tabId));
    }

    /**
     * Refuses a share that is not this tab's, so a console route addressed by a pair means the pair. A share id
     * matched with another of the restaurant's tab ids answers exactly what an unknown one answers, which is the
     * rule the diner's side already applies through {@code TabService.shareOf}.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when this restaurant has no such share,
     *         or it belongs to another tab
     */
    @PreAuthorize("hasAuthority('PERM_TAB_READ')")
    public void requireShareOfTab(UUID tabId, UUID shareId) {
        TenantId tenant = TenantContext.requireTenantId();
        shares.findByRestaurantIdAndId(tenant.value(), shareId)
                .map(TabShare::getTabId)
                .filter(owner -> owner.equals(tabId))
                .orElseThrow(TabRules::notFound);
    }

    /**
     * Closes a tab and records why.
     *
     * <p>Closing a settling tab voids every planned share, expires the hosted session of every paying one and then
     * voids it, leaves every paid share alone with its receipt and refund history, and writes the amount due less
     * what was paid as the unpaid remainder. {@code paid_centavos} is not touched, so the money three diners did
     * pay stays counted and the fourth diner's absence is a number rather than a missing row.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} for a tab this restaurant does not have,
     *         {@code 409} when the caller's key already named a different act
     */
    @PreAuthorize("hasAuthority('PERM_TAB_CLOSE')")
    public TabViews.StaffTabDetail close(UUID tabId, CloseTabRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();
        List<UUID> paying = transaction.execute(status -> {
            Optional<TabStaffAction> replayed = replay(tenant, request.clientRequestId(), tabId);
            if (replayed.isPresent()) {
                requireSameClose(replayed.get(), request);
                return List.<UUID>of();
            }
            Tab tab = tabs.lockByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound);
            if (tab.getStatus() == TabStatus.CLOSED) {
                return List.<UUID>of();
            }
            return payingShares(tenant, tabId);
        });
        // The provider calls happen with no transaction open, which is why this is three steps and not one.
        Objects.requireNonNull(paying, "paying")
                .forEach(shareId -> expiry.expireUnpaidShareCheckout(tenant, shareId));

        return transaction.execute(status -> {
            Optional<TabStaffAction> replayed = replay(tenant, request.clientRequestId(), tabId);
            if (replayed.isPresent()) {
                requireSameClose(replayed.get(), request);
                return detail(tenant, tabId);
            }
            Tab tab = tabs.lockByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound);
            if (tab.getStatus() == TabStatus.CLOSED) {
                return detail(tenant, tabId);
            }
            int voided = splits.findLiveByRestaurantIdAndTabId(tenant.value(), tabId)
                    .map(live -> plans.voidUnpaidShares(tenant, live))
                    .orElse(0);
            long unpaid = Math.max(0,
                    Math.subtractExact(tab.getAmountDueCentavos(), tab.getPaidCentavos()));
            tab.close(request.reason(), actor, unpaid, clock.instant());
            tabs.saveAndFlush(tab);
            actions.saveAndFlush(TabStaffAction.record(tenant, tabId, null, TabStaffAction.Action.CLOSE_TAB,
                    request.reason().name(), request.note(), actor, null, request.clientRequestId(),
                    clock.instant()));
            audit.record(AuditEvent.TAB_CLOSED, tabId, TabNumbers.label(tab.getTabNumber()),
                    AuditDetails.of(AuditEvent.TAB_CLOSED)
                            .text("reasonCode", request.reason().name())
                            .centavos("unsettledCentavos", unpaid)
                            .build(),
                    request.clientRequestId(), null);
            LOG.info("Tab closed tabNumber={} reason={} sharesVoided={} unpaidCentavos={}", tab.getTabNumber(),
                    request.reason(), voided, unpaid);
            return detail(tenant, tabId);
        });
    }

    /**
     * Moves a tab, and the kitchen tickets of its live rounds, to another table. The party changed tables, so the
     * bill goes with them; without rewriting the rounds the board and the printed ticket would keep naming the old
     * table and the cook would deliver the food to the wrong one.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} for a tab or table this restaurant does
     *         not have, {@code 409} when the target already has a bill of its own or the key named a different act
     */
    @PreAuthorize("hasAuthority('PERM_TAB_MOVE')")
    public TabViews.StaffTabDetail move(UUID tabId, MoveTabRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();
        return transaction.execute(status -> {
            Optional<TabStaffAction> replayed = replay(tenant, request.clientRequestId(), tabId);
            if (replayed.isPresent()) {
                requireSameMove(replayed.get(), request,
                        tabs.findByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound));
                return detail(tenant, tabId);
            }
            Tab tab = tabs.lockByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound);
            if (tab.getStatus() == TabStatus.CLOSED) {
                return detail(tenant, tabId);
            }
            TableDirectory.ActiveTable target = tables.findActive(tenant, request.tableId())
                    .orElseThrow(TabRules::notFound);
            if (!target.id().equals(tab.getTableId())) {
                tabs.findLiveByRestaurantIdAndTableId(tenant.value(), target.id())
                        .ifPresent(existing -> {
                            throw TabRules.tableHasLiveTab(target.label());
                        });
            }
            Instant now = clock.instant();
            String movedFrom = tab.getTableLabel();
            tab.moveTo(target.id(), target.label(), now);
            tabs.saveAndFlush(tab);
            int moved = orders.moveTabRounds(tenant, tabId, target.id(), target.label(), now);
            actions.saveAndFlush(TabStaffAction.record(tenant, tabId, null, TabStaffAction.Action.MOVE_TAB, null,
                    null, actor, null, request.clientRequestId(), now));
            audit.record(AuditEvent.TAB_MOVED, tabId, TabNumbers.label(tab.getTabNumber()),
                    AuditDetails.of(AuditEvent.TAB_MOVED)
                            .text("fromTableLabel", movedFrom)
                            .text("toTableLabel", target.label())
                            .build(),
                    request.clientRequestId(), null);
            LOG.info("Tab moved tabNumber={} roundsMoved={}", tab.getTabNumber(), moved);
            return detail(tenant, tabId);
        });
    }

    /**
     * Voids one unpaid share. A planned share is voided outright and a paying one has its hosted session expired
     * first; a paid share is never voidable, because money that arrived is unmade by a refund and nothing else.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} for a share this tab does not have,
     *         {@code 409} when the share is already paid or the key named a different act
     */
    @PreAuthorize("hasAnyAuthority('PERM_TAB_SHARE_VOID', 'PERM_TAB_SHARE_VOID_VIA_OVERRIDE')")
    public TabViews.StaffTabDetail voidShare(UUID tabId, UUID shareId, VoidShareRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();
        // Refused before the hosted session is expired, so a cashier who needs a manager is told to fetch one
        // rather than having a diner's checkout closed on the way to a 403. The grant itself is spent in the
        // transaction that performs the void, so a rolled-back void leaves it spendable.
        overrides.requireReachable(StaffPermission.TAB_SHARE_VOID, request.managerOverrideToken());
        boolean paying = Boolean.TRUE.equals(transaction.execute(status -> {
            Optional<TabStaffAction> replayed = replay(tenant, request.clientRequestId(), tabId);
            if (replayed.isPresent()) {
                requireSameVoid(replayed.get(), shareId);
                return false;
            }
            TabShare share = share(tenant, tabId, shareId);
            if (share.getStatus() == TabShareStatus.PAID) {
                throw TabRules.tabShareNotPayable();
            }
            return share.getStatus() == TabShareStatus.PAYING;
        }));
        if (paying) {
            expiry.expireUnpaidShareCheckout(tenant, shareId);
        }
        return transaction.execute(status -> {
            Optional<TabStaffAction> replayed = replay(tenant, request.clientRequestId(), tabId);
            if (replayed.isPresent()) {
                requireSameVoid(replayed.get(), shareId);
                return detail(tenant, tabId);
            }
            UUID grantId = overrides.require(StaffPermission.TAB_SHARE_VOID, request.managerOverrideToken())
                    .orElse(null);
            TabShare share = shares.lockByRestaurantIdAndId(tenant.value(), shareId)
                    .filter(candidate -> candidate.getTabId().equals(tabId))
                    .orElseThrow(TabRules::notFound);
            if (share.getStatus() == TabShareStatus.PAID) {
                throw TabRules.tabShareNotPayable();
            }
            Instant now = clock.instant();
            if (share.getStatus().isPayable()) {
                share.markVoid(now);
                shares.saveAndFlush(share);
            }
            actions.saveAndFlush(TabStaffAction.record(tenant, tabId, shareId,
                    TabStaffAction.Action.VOID_SHARE, request.reasonCode().name(), request.note(), actor, null,
                    request.clientRequestId(), now));
            audit.record(AuditEvent.TAB_SHARE_VOIDED, shareId, null,
                    AuditDetails.of(AuditEvent.TAB_SHARE_VOIDED)
                            .text("reasonCode", request.reasonCode().name())
                            .centavos("amountCentavos", share.getAmountDueCentavos())
                            .build(),
                    request.clientRequestId(), grantId);
            LOG.info("Tab share voided shareIndex={} reason={}", share.getShareIndex(), request.reasonCode());
            return detail(tenant, tabId);
        });
    }

    /** Appends the act of refunding one share to the tab's own trail, which is where a tab act belongs. */
    public void recordRefund(TenantId tenant, UUID tabId, UUID shareId, String reasonCode, String note,
            UUID actor, UUID refundId, UUID clientRequestId, Instant at) {
        actions.saveAndFlush(TabStaffAction.record(tenant, tabId, shareId, TabStaffAction.Action.REFUND_SHARE,
                reasonCode, note, actor, refundId, clientRequestId, at));
    }

    // -------------------------------------------------------------------------------------------- reads

    private TabViews.StaffTabDetail detail(TenantId tenant, UUID tabId) {
        Tab tab = tabs.findByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound);
        TabViews.StaffTabSummary summary = store.summary(tenant, tabId)
                .map(StaffTabService::summary)
                .orElseThrow(TabRules::notFound);
        List<TabStore.Round> rounds = store.rounds(tenant, tabId);
        List<TabViews.StaffRound> roundViews = new ArrayList<>(rounds.size());
        for (TabStore.Round round : rounds) {
            roundViews.add(new TabViews.StaffRound(round.orderId(), round.orderNumber(), round.roundSequence(),
                    round.chairLabel(), round.status(), round.placedAt(), round.netCentavos(),
                    round.status().isCancellable() && !store.roundIsSettled(tenant, round.orderId())));
        }
        TabSplit live = splits.findLiveByRestaurantIdAndTabId(tenant.value(), tabId).orElse(null);
        TabViews.Split split = live == null ? null : shareViews.split(tenant, live);
        List<TabViews.StaffShare> shareViewsList = new ArrayList<>();
        for (TabShare share : shares.findByRestaurantIdAndTabIdOrderByShareIndexAsc(tenant.value(), tabId)) {
            shareViewsList.add(TabViews.StaffShare.of(shareViews.share(tenant, share),
                    share.getPaymentReference(), share.getPaidAt(),
                    receipts.issuedShareReceiptNumber(tenant, share.getId()).orElse(null),
                    refunds.refundsForShare(tenant, share.getId())));
        }
        long gross = 0;
        long merchantDiscount = 0;
        for (TabStore.RoundLine line : store.liveRoundLines(tenant, tabId)) {
            gross = Math.addExact(gross, line.lineTotalCentavos());
            merchantDiscount = Math.addExact(merchantDiscount, line.merchantDiscountCentavos());
        }
        long serviceCharge = 0;
        long payable = 0;
        for (TabViews.StaffShare share : shareViewsList) {
            serviceCharge = Math.addExact(serviceCharge, share.serviceChargeCentavos());
            payable = Math.addExact(payable, share.payableCentavos());
        }
        if (shareViewsList.isEmpty()) {
            payable = Math.subtractExact(gross, merchantDiscount);
            serviceCharge = Math.subtractExact(tab.getAmountDueCentavos(), payable);
        }
        return TabViews.StaffTabDetail.of(summary, tab.getServiceChargeRateBp(), serviceCharge, gross,
                merchantDiscount, payable, split, List.copyOf(roundViews), List.copyOf(shareViewsList));
    }

    private static TabViews.StaffTabSummary summary(TabStore.Summary row) {
        return new TabViews.StaffTabSummary(row.id(), row.tabNumber(), row.tableLabel(), row.status(),
                row.closedReason(), row.openedAt(), row.closedAt(), row.flaggedAt(), row.roundCount(),
                row.shareCount(), row.paidShareCount(), row.amountDueCentavos(), row.paidCentavos(),
                row.unpaidCentavos(), CURRENCY);
    }

    private List<UUID> payingShares(TenantId tenant, UUID tabId) {
        List<UUID> paying = new ArrayList<>();
        shares.findByRestaurantIdAndTabIdOrderByShareIndexAsc(tenant.value(), tabId).stream()
                .filter(share -> share.getStatus() == TabShareStatus.PAYING)
                .forEach(share -> paying.add(share.getId()));
        return List.copyOf(paying);
    }

    private TabShare share(TenantId tenant, UUID tabId, UUID shareId) {
        return shares.findByRestaurantIdAndId(tenant.value(), shareId)
                .filter(share -> share.getTabId().equals(tabId))
                .orElseThrow(TabRules::notFound);
    }

    // ------------------------------------------------------------------------------------------ replays

    /**
     * The act this caller key already wrote for this restaurant. A key that named an act on another tab is a
     * reused key: answering with this tab's state would tell the caller their request succeeded when it never ran.
     */
    private Optional<TabStaffAction> replay(TenantId tenant, UUID clientRequestId, UUID tabId) {
        return actions.findByRestaurantIdAndClientRequestId(tenant.value(), clientRequestId)
                .map(action -> {
                    if (!action.getTabId().equals(tabId)) {
                        throw TabRules.requestKeyReused();
                    }
                    return action;
                });
    }

    private static void requireSameClose(TabStaffAction earlier, CloseTabRequest request) {
        if (earlier.getAction() != TabStaffAction.Action.CLOSE_TAB
                || !request.reason().name().equals(earlier.getReasonCode())
                || !Objects.equals(request.note(), earlier.getNote())) {
            throw TabRules.requestKeyReused();
        }
    }

    /**
     * A replayed move is the same act when it names the table the tab is already on. The target is not stored on
     * the act row because the move itself records it: the tab's own table <em>is</em> where the earlier call put
     * it, so comparing against that is exact rather than a second copy that could drift.
     */
    private static void requireSameMove(TabStaffAction earlier, MoveTabRequest request, Tab tab) {
        if (earlier.getAction() != TabStaffAction.Action.MOVE_TAB
                || !request.tableId().equals(tab.getTableId())) {
            throw TabRules.requestKeyReused();
        }
    }

    private static void requireSameVoid(TabStaffAction earlier, UUID shareId) {
        if (earlier.getAction() != TabStaffAction.Action.VOID_SHARE
                || !shareId.equals(earlier.getShareId())) {
            throw TabRules.requestKeyReused();
        }
    }
}
