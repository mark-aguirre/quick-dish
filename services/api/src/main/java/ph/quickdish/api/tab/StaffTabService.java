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
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.discount.StatutoryDiscountService.ClaimView;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.identity.OverrideService;
import ph.quickdish.api.identity.StaffPermission;
import ph.quickdish.api.ordering.OrderAmendment;
import ph.quickdish.api.ordering.OrderChannel;
import ph.quickdish.api.ordering.PlacedRound;
import ph.quickdish.api.ordering.StartCheckoutCommand;
import ph.quickdish.api.payment.OrderRefundQuery;
import ph.quickdish.api.payment.PaymentExpiryService;
import ph.quickdish.api.receipt.ReceiptService;
import ph.quickdish.api.tab.TabRequests.CloseTabRequest;
import ph.quickdish.api.tab.TabRequests.CreateSplitRequest;
import ph.quickdish.api.tab.TabRequests.MoveTabRequest;
import ph.quickdish.api.tab.TabRequests.VoidShareRequest;

/**
 * What a member of the restaurant's counter staff may do to a tab: list them, read one, open or join a table's,
 * add a round to it, prepare its split, close it, move it and void one unpaid share of it. Kitchen staff have no
 * access at all, not even read.
 *
 * <p>The three acts that serve a table — opening the tab, keying a round and preparing the bill — exist so that a
 * diner who cannot or will not use the QR flow is still served. They reuse the diner's own pricing, promotion,
 * stock, kitchen, split, claim, receipt and payment paths without exception; what they add is the author, the
 * channel and the trail row that says a member of staff did it.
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
    private final TabService sessions;
    private final TabRoundService rounds;
    private final StatutoryDiscountService discounts;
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
            TabService sessions, TabRoundService rounds, StatutoryDiscountService discounts,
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
        this.sessions = sessions;
        this.rounds = rounds;
        this.discounts = discounts;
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

    /**
     * One act on a tab and whether this request performed it, so the controller answers {@code 201} for work it
     * did and {@code 200} for a repeat that found the work already done.
     */
    public record TabAct(TabViews.StaffTabDetail detail, boolean created) {
    }

    /**
     * Opens a table's tab from the console, or joins the one it already has.
     *
     * <p>Joining is the same act as opening, which is what makes this safe to repeat: a cashier who taps twice, or
     * whose first response was lost, gets the one tab that table has. It takes the restaurant's ordering mode from
     * the row the table lock share-locked, so a restaurant that runs pay-per-order answers the same {@code 404} an
     * unknown table answers and discloses nothing about its settings.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when this restaurant has no such usable
     *         table or runs no tabs at all, {@code 409} when the caller's key already named a different act,
     *         {@code 423} when ordering is paused and a tab would have to be opened
     */
    @PreAuthorize("hasAuthority('PERM_TAB_OPEN')")
    public TabAct openTab(TabRequests.OpenTabRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();
        return transaction.execute(status -> {
            Optional<TabStaffAction> replayed = actions
                    .findByRestaurantIdAndClientRequestId(tenant.value(), request.clientRequestId());
            if (replayed.isPresent()) {
                TabStaffAction earlier = replayed.get();
                Tab named = tabs.findByRestaurantIdAndId(tenant.value(), earlier.getTabId())
                        .orElseThrow(TabRules::notFound);
                if (earlier.getAction() != TabStaffAction.Action.OPEN_TAB
                        || !request.tableId().equals(named.getTableId())) {
                    throw TabRules.requestKeyReused();
                }
                return new TabAct(detail(tenant, named.getId()), false);
            }
            // Read before the open, because opening and joining answer the same thing and only the console's
            // status code tells them apart.
            boolean joined = tabs.findLiveByRestaurantIdAndTableId(tenant.value(), request.tableId()).isPresent();
            TabService.Opened opened = sessions.openOrJoinForStaff(tenant, request.tableId());
            Tab tab = tabs.findByRestaurantIdAndId(tenant.value(), opened.tabId())
                    .orElseThrow(TabRules::notFound);
            Instant now = clock.instant();
            actions.saveAndFlush(TabStaffAction.record(tenant, tab.getId(), null,
                    TabStaffAction.Action.OPEN_TAB, null, null, actor, null, request.clientRequestId(), now));
            audit.record(AuditEvent.TAB_OPENED_BY_STAFF, tab.getId(), TabNumbers.label(tab.getTabNumber()),
                    AuditDetails.of(AuditEvent.TAB_OPENED_BY_STAFF)
                            .text("tableLabel", tab.getTableLabel())
                            .build(),
                    request.clientRequestId(), null);
            LOG.info("Tab opened by staff tabNumber={} joined={}", tab.getTabNumber(), joined);
            return new TabAct(detail(tenant, tab.getId()), !joined);
        });
    }

    /**
     * Adds one round a member of staff keyed to this tab, with the cashier recorded as its author.
     *
     * <p>It is the diner's round in every respect that matters to the money and the kitchen: the same pricing, the
     * same promotions, the same stock reservation, the same station tickets and the same {@code NEW} status, so
     * the food is cooked immediately and no payment is taken. The one difference is where it came from — the
     * channel is {@code DINE_IN_STAFF} and the order names the cashier — which is what the reports and the
     * kitchen ticket already read off a counter sale.
     *
     * <p>A Senior or PWD claim cannot ride on a round and the order path refuses one: a claim belongs to the share
     * its holder pays, which is where {@link #createSplit} attaches it.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} for a cart that breaks its own rules,
     *         {@code 404} for a tab this restaurant does not have, {@code 409} when the tab is settling or
     *         closed, a dish is sold out or the key named different food, {@code 423} while ordering is paused
     */
    @PreAuthorize("hasAuthority('PERM_ORDER_CREATE')")
    public TabAct addRound(UUID tabId, TabRequests.StaffRoundRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();
        return transaction.execute(status -> {
            Optional<TabStaffAction> replayed = replay(tenant, request.clientRequestId(), tabId);
            if (replayed.isPresent() && replayed.get().getAction() != TabStaffAction.Action.ADD_ROUND) {
                throw TabRules.requestKeyReused();
            }
            Tab tab = tabs.findByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound);
            // The resolution is a plain record of where the food is going: no scene token is involved and none is
            // minted. The table's own facts are re-read under the lock the round takes, exactly as the counter
            // order path does it.
            TableResolution resolution = new TableResolution(tenant, tab.getTableId(), tab.getTableLabel(), null,
                    null, true, null, null);
            StartCheckoutCommand diner = request.toCheckoutRequest().toCommand(resolution);
            StartCheckoutCommand command = new StartCheckoutCommand(diner.table(), diner.clientRequestId(),
                    diner.items(), null, diner.promoCode(), diner.bundles(), OrderChannel.DINE_IN_STAFF, actor);
            TabRoundService.Placed placed = rounds.addStaffRound(tenant, tabId, command);
            PlacedRound round = placed.round();
            if (replayed.isEmpty()) {
                Instant now = clock.instant();
                actions.saveAndFlush(TabStaffAction.record(tenant, tabId, null,
                        TabStaffAction.Action.ADD_ROUND, null, null, actor, null, request.clientRequestId(),
                        now));
                audit.record(AuditEvent.TAB_ROUND_ADDED_BY_STAFF, tabId, TabNumbers.label(tab.getTabNumber()),
                        AuditDetails.of(AuditEvent.TAB_ROUND_ADDED_BY_STAFF)
                                .number("roundSequence", round.roundSequence())
                                .number("lineCount", command.items() == null ? 0 : command.items().lines().size())
                                .centavos("netCentavos", round.netCentavos())
                                .build(),
                        request.clientRequestId(), null);
            }
            LOG.info("Round added by staff tabNumber={} roundSequence={} replayed={}", tab.getTabNumber(),
                    round.roundSequence(), round.replayed());
            return new TabAct(detail(tenant, tabId), !round.replayed());
        });
    }

    /**
     * Prepares the tab's split plan at the counter, and verifies a claim it carries in the same transaction.
     *
     * <p>The plan itself is the diners' own: the same allocation, the same best-eligible selection between the
     * restaurant's promotion and the statutory benefit, the same service charge and the same frozen amounts. Two
     * things are this path's:
     * <ol>
     *   <li>the acknowledgement behind a claim is recorded as a counter attestation naming this cashier, because
     *       they are the person who showed the claimant the notice;</li>
     *   <li>the claim is <strong>verified here</strong>, because the cashier is holding the identification, which
     *       is what verification means. Without it the share's tender would stall behind an administrator: cash
     *       cannot be taken for a share whose claim is undecided.</li>
     * </ol>
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} for a body that breaks its own shape
     *         rules, {@code 404} for a tab this restaurant does not have, {@code 409} when a plan is already live,
     *         the tab is not open, part of the bill is paid or the key named a different act, {@code 422} when the
     *         assignment does not cover every live unit exactly once, a share prices to nothing, the tab holds a
     *         round with no seat on a seat split, or the payer asked for the unlawful one of the two discounts
     */
    @PreAuthorize("hasAuthority('PERM_TAB_SPLIT_CREATE')")
    public TabAct createSplit(UUID tabId, CreateSplitRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();
        return transaction.execute(status -> {
            Optional<TabStaffAction> replayed = replay(tenant, request.clientRequestId(), tabId);
            if (replayed.isPresent() && replayed.get().getAction() != TabStaffAction.Action.CREATE_SPLIT) {
                throw TabRules.requestKeyReused();
            }
            Tab tab = tabs.findByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound);
            TabSplitService.Created created = plans.create(tenant, tabId, request,
                    new TabSplitService.CounterAttestation(actor));
            if (created.created()) {
                verifyShareClaim(tenant, created.split(), request, actor);
                Instant now = clock.instant();
                actions.saveAndFlush(TabStaffAction.record(tenant, tabId, null,
                        TabStaffAction.Action.CREATE_SPLIT, null, null, actor, null, request.clientRequestId(),
                        now));
                audit.record(AuditEvent.TAB_SPLIT_PREPARED_BY_STAFF, tabId,
                        TabNumbers.label(tab.getTabNumber()),
                        AuditDetails.of(AuditEvent.TAB_SPLIT_PREPARED_BY_STAFF)
                                .text("mode", request.mode().name())
                                .number("shareCount", created.split().shareCount())
                                .centavos("amountDueCentavos", created.split().amountDueCentavos())
                                .build(),
                        request.clientRequestId(), null);
                LOG.info("Tab split prepared by staff tabNumber={} mode={} shares={}", tab.getTabNumber(),
                        request.mode(), created.split().shareCount());
            }
            return new TabAct(detail(tenant, tabId), created.created());
        });
    }

    /**
     * Verifies the claim the cashier entered against the share that made it, in this same transaction and with
     * them recorded as the staff member who decided it. A claim that is already decided is left exactly as it is,
     * so nothing is decided twice.
     */
    private void verifyShareClaim(TenantId tenant, TabViews.Split split, CreateSplitRequest request, UUID actor) {
        if (request.statutoryClaim() == null) {
            return;
        }
        UUID shareId = split.shares().stream()
                .filter(share -> share.shareIndex() == request.statutoryClaim().shareIndex())
                .map(TabViews.Share::id)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("A claimed share is missing from its own plan"));
        ClaimView claim = discounts.findForShare(tenant, shareId)
                .orElseThrow(() -> new IllegalStateException("A claimed share has no claim"));
        if (claim.status() != StatutoryClaimStatus.PENDING) {
            return;
        }
        ClaimView decided = discounts.verify(tenant, claim.claimId(), claim.version(), actor);
        audit.record(AuditEvent.DISCOUNT_CLAIM_VERIFIED, decided.claimId(), null,
                AuditDetails.of(AuditEvent.DISCOUNT_CLAIM_VERIFIED)
                        .text("claimType", decided.type().name())
                        .centavos("discountCentavos", decided.calculation().discountCentavos())
                        .build());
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
            roundViews.add(new TabViews.StaffRound(round.orderId(), round.publicId(), round.orderNumber(),
                    round.roundSequence(), round.chairLabel(), round.status(), round.placedAt(),
                    round.netCentavos(), store.roundItems(tenant, round.orderId()),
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
