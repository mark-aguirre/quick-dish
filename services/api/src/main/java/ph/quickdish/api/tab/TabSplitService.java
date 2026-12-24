package ph.quickdish.api.tab;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.ClaimConsentChannel;
import ph.quickdish.api.discount.DiscountSelection;
import ph.quickdish.api.discount.DiscountSelectionOption;
import ph.quickdish.api.discount.MerchantAdjustment;
import ph.quickdish.api.discount.StatutoryCalculation;
import ph.quickdish.api.discount.StatutoryClaimRejectedEvent;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.discount.UnlawfulDiscountPreferenceException;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.ordering.PublicOrderView;
import ph.quickdish.api.payment.SettlementLedger;
import ph.quickdish.api.promotion.PromotionPolicy;
import ph.quickdish.api.tab.TabRequests.AssignmentRequest;
import ph.quickdish.api.tab.TabRequests.CreateSplitRequest;
import ph.quickdish.api.tab.TabRequests.ShareClaimRequest;

/**
 * Splitting one bill into shares, cancelling that plan, and voiding a single share of it.
 *
 * <p>A plan prices every share at once and freezes the tab's amount due. That is forced by the arithmetic rather
 * than chosen: the service charge is computed on the tab's post-discount total and a statutory claim on one share
 * moves that total, so share amounts are only well defined relative to each other. Pricing each share as it is paid
 * would make the last payer absorb every rounding and every discount decision made after theirs, and two diners
 * paying at the same moment would compute two different remainders.
 *
 * <p>The order of work is therefore fixed, and it is also the order the foreign keys require:
 * <ol>
 *   <li>allocate the live rounds' lines to shares ({@link TabAllocationPlan});</li>
 *   <li>price every share — unclaimed ones through the statutory calculator, a claimed one through the
 *       best-eligible selection, so the claimant gets the better lawful outcome and never both discounts;</li>
 *   <li>compute the service charge once on the sum of the payables and allocate it across the shares
 *       ({@link TabMoney}), which fixes the plan's total;</li>
 *   <li>write the plan, the shares and the frozen allocation, then the claim, the calculation and the recorded
 *       decision, and finally point each share at them.</li>
 * </ol>
 */
@Service
public class TabSplitService {

    private static final Logger LOG = LoggerFactory.getLogger(TabSplitService.class);

    private final TabRepository tabs;
    private final TabSplitRepository splits;
    private final TabShareRepository shares;
    private final TabShareItemRepository shareItems;
    private final TabStore store;
    private final StatutoryDiscountService discounts;
    private final SettlementLedger settlements;
    private final TabShareViews views;
    private final Clock clock;

    TabSplitService(TabRepository tabs, TabSplitRepository splits, TabShareRepository shares,
            TabShareItemRepository shareItems, TabStore store, StatutoryDiscountService discounts,
            SettlementLedger settlements, TabShareViews views, Clock clock) {
        this.settlements = settlements;
        this.tabs = tabs;
        this.splits = splits;
        this.shares = shares;
        this.shareItems = shareItems;
        this.store = store;
        this.discounts = discounts;
        this.views = views;
        this.clock = clock;
    }

    /** The plan and whether this request created it, so the controller answers 201 or 200. */
    public record Created(TabViews.Split split, boolean created) {
    }

    /**
     * The member of staff who showed the claimant the privacy notice at the counter. It is passed in rather than
     * read from the body, because the channel of an acknowledgement is derived from who is calling and a request
     * can never claim to be a counter.
     */
    public record CounterAttestation(UUID staffUserId) {

        public CounterAttestation {
            Objects.requireNonNull(staffUserId, "staffUserId");
        }
    }

    /**
     * Creates the plan and prices its shares.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} for a body that breaks its own shape
     *         rules, {@code 409} when a plan is already live, the tab is not open, or a share of this tab is
     *         already paid ({@code tab-partly-paid}), {@code 422} when the
     *         assignment does not cover every live unit exactly once, a share prices to nothing, or the payer
     *         asked for the unlawful one of the two discounts
     */
    @Transactional
    public Created create(TenantId tenant, UUID tabId, CreateSplitRequest request) {
        return create(tenant, tabId, request, null);
    }

    /**
     * The same plan, prepared at the counter. The only difference is whose acknowledgement a claim on one of its
     * shares records: a cashier standing in front of the claimant attests to having shown them the notice, and
     * the row names that cashier, where a diner's own tick names nobody.
     *
     * @param attestation the cashier preparing the plan, or null when the diners are splitting it themselves
     */
    @Transactional
    public Created create(TenantId tenant, UUID tabId, CreateSplitRequest request,
            CounterAttestation attestation) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(request, "request");
        requireShape(request);

        Optional<TabSplit> replayed = splits.findByRestaurantIdAndClientRequestId(tenant.value(),
                request.clientRequestId());
        if (replayed.isPresent()) {
            TabSplit earlier = replayed.get();
            if (!earlier.getTabId().equals(tabId) || earlier.getMode() != request.mode()) {
                throw TabRules.requestKeyReused();
            }
            return new Created(views.split(tenant, earlier), false);
        }

        Tab tab = tabs.lockByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound);
        switch (tab.getStatus()) {
            case SETTLING -> throw TabRules.tabSplitExists();
            case CLOSED -> throw TabRules.tabClosed();
            case OPEN -> {
                // Continue below.
            }
        }
        if (store.paidShareTotal(tenant, tabId) > 0) {
            // A plan prices the whole live bill and nothing deducts what an earlier plan's share already paid, so
            // a second plan would charge the table for that portion twice. The one way to get here is a rejected
            // claim reopening a tab a diner had already paid a share of, and the remainder is settled by staff.
            LOG.warn("A split was refused: part of this bill is already paid tabNumber={}", tab.getTabNumber());
            throw TabRules.tabPartlyPaid();
        }

        List<TabStore.RoundLine> roundLines = store.liveRoundLines(tenant, tabId);
        if (roundLines.isEmpty()) {
            throw TabRules.unprocessable("This tab has nothing to split yet. Order a round first.");
        }
        List<TabAllocationPlan.Share> allocation = allocate(tenant, tabId, request, roundLines);
        List<TabStore.Footprint> footprints = store.promotionFootprints(tenant, tabId);

        // Every share is priced before any amount is decided, because a claimed share's selection can leave it
        // with a larger payable than plain arithmetic suggests: the statutory option is sometimes worth less than
        // the promotion it displaces, and the tab's total is only final once every selection has been made.
        List<Priced> priced = new ArrayList<>(allocation.size());
        for (TabAllocationPlan.Share share : allocation) {
            priced.add(price(tenant, share, request.statutoryClaim(), footprints));
        }
        TabMoney.Priced money = TabMoney.price(priced.stream().map(Priced::payableCentavos).toList(),
                tab.getServiceChargeRateBp());

        Instant now = clock.instant();
        UUID splitId = UUID.randomUUID();
        int planOrdinal = store.countSplits(tenant, tabId) + 1;
        TabSplit split = splits.saveAndFlush(TabSplit.create(tenant, splitId, tabId, request.mode(),
                allocation.size(), money.amountDueCentavos(), request.clientRequestId(), now));

        for (int index = 0; index < allocation.size(); index++) {
            TabAllocationPlan.Share allocated = allocation.get(index);
            Priced pricing = priced.get(index);
            TabMoney.Share amounts = money.shares().get(index);
            if (amounts.amountDueCentavos() == 0 && pricing.merchantDiscountCentavos() == 0) {
                // A share worth nothing for no promotion reason is a plan nobody can pay, and a zero-amount
                // payment is a row the database refuses anyway.
                LOG.warn("A split was refused: a share has nothing to pay shareIndex={}", index);
                throw TabRules.tabShareNotPayableAmount();
            }
            UUID shareId = UUID.randomUUID();
            TabShare stored = shares.saveAndFlush(TabShare.planned(tenant, shareId, tabId, splitId,
                    allocated.shareIndex(), allocated.label(), allocated.chairId(), allocated.chairLabel(),
                    TabNumbers.paymentReference(tab.getTabNumber(), planOrdinal, allocated.shareIndex()),
                    allocated.grossCentavos(), pricing.merchantDiscountCentavos(), amounts.payableCentavos(),
                    amounts.serviceChargeCentavos(), amounts.amountDueCentavos(), null, null, now));
            for (TabAllocationPlan.Line line : allocated.lines()) {
                shareItems.saveAndFlush(TabShareItem.allocate(tenant, shareId, line.orderId(),
                        line.orderItemId(), request.mode(), line.quantity(), line.grossCentavos(),
                        line.merchantDiscountCentavos(), line.taxTreatment(), line.statutoryDiscountEligible(),
                        now));
            }
            StatutoryClaimStatus claimStatus = record(tenant, stored, pricing, attestation);
            if (claimStatus != StatutoryClaimStatus.PENDING) {
                // What this share owes, frozen in the transaction that froze the plan, so every tender against it
                // is measured against one figure. A share whose claim is still waiting for verification is left
                // without a row on purpose: its amount is not final until the claim is decided, and it gets its
                // row at its first tender instead.
                settlements.openForShare(tenant, shareId, amounts.amountDueCentavos(), now);
            }
        }

        tab.startSettling(money.amountDueCentavos(), now);
        tabs.saveAndFlush(tab);
        LOG.info("Tab split created tabNumber={} mode={} shares={} amountDueCentavos={} serviceChargeCentavos={}",
                tab.getTabNumber(), request.mode(), allocation.size(), money.amountDueCentavos(),
                money.serviceChargeCentavos());
        return new Created(views.split(tenant, split), true);
    }

    /**
     * Cancels the plan and reopens the tab for more rounds. It is allowed only while nothing has been paid: once
     * any share is paying or paid, the plan is a settlement in progress and unmaking it would unmake money that
     * already moved. A plan that is already cancelled answers as cancelled, so a repeated tap is safe.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when this restaurant has no such plan on
     *         that tab, {@code 409 tab-split-paid} when a share is paying or paid
     */
    @Transactional
    public void cancel(TenantId tenant, UUID tabId, UUID splitId) {
        Objects.requireNonNull(tenant, "tenant");
        Tab tab = tabs.lockByRestaurantIdAndId(tenant.value(), tabId).orElseThrow(TabRules::notFound);
        TabSplit split = splits.findByRestaurantIdAndId(tenant.value(), splitId)
                .filter(candidate -> candidate.getTabId().equals(tabId))
                .orElseThrow(TabRules::notFound);
        if (!split.isLive()) {
            return;
        }
        List<TabShare> planned = shares.findByRestaurantIdAndSplitIdOrderByShareIndexAsc(tenant.value(), splitId);
        if (planned.stream().anyMatch(share -> share.getStatus() == TabShareStatus.PAYING
                || share.getStatus() == TabShareStatus.PAID)) {
            throw TabRules.tabSplitPaid();
        }
        Instant now = clock.instant();
        planned.forEach(share -> {
            share.markVoid(now);
            shares.saveAndFlush(share);
        });
        split.cancel(now);
        splits.saveAndFlush(split);
        tab.reopen(TabMoney.runningAmountDue(store.liveRoundNet(tenant, tabId), tab.getServiceChargeRateBp()),
                now);
        tabs.saveAndFlush(tab);
        LOG.info("Tab split cancelled tabNumber={} shares={}", tab.getTabNumber(), planned.size());
    }

    /**
     * Voids every unpaid share of a plan and cancels it, which is what closing a settling tab and rejecting a
     * share's claim both need. A paid share is left exactly as it is, with its receipt and refund history.
     *
     * <p>A share that is {@code PAYING} is voided without expiring its provider session here: the caller may be
     * inside a transaction, and a provider call must never be. The session is closed by the expiry pass instead,
     * and a provider event that arrives for a share this voided is refused by {@link TabPaymentRelease} and
     * handled as money received against a bill nobody owes, through the refund and reconciliation path.
     *
     * @return how many shares were voided
     */
    @Transactional(propagation = Propagation.MANDATORY)
    int voidUnpaidShares(TenantId tenant, TabSplit split) {
        Instant now = clock.instant();
        int voided = 0;
        for (TabShare share : shares.findByRestaurantIdAndSplitIdOrderByShareIndexAsc(tenant.value(),
                split.getId())) {
            if (!share.getStatus().isPayable()) {
                continue;
            }
            share.markVoid(now);
            shares.saveAndFlush(share);
            voided++;
        }
        split.cancel(now);
        splits.saveAndFlush(split);
        return voided;
    }

    /**
     * A member of staff rejected the evidence behind a share's statutory claim. A rejection raises that payer's
     * amount, and a plan's total is frozen, so the plan cannot be repriced: its unpaid shares are voided, the plan
     * is cancelled and the tab reopens, and the diners split again at the undiscounted price. Shares that were
     * already paid keep their money, their receipts and their refund history.
     *
     * <p>When one of those shares was already paid, the reopened tab takes no second plan: {@link #create} answers
     * {@code 409 tab-partly-paid}, because a plan prices the whole live bill and would ask the table to pay the
     * paid portion again. Staff settle that remainder from the console. {@link #cancel} cannot reach the same
     * state, because it refuses a plan with a paying or paid share.
     *
     * <p>It runs synchronously inside the deciding transaction, so the rejection and what it does to the tab
     * commit together or not at all.
     */
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void onClaimRejected(StatutoryClaimRejectedEvent rejected) {
        Objects.requireNonNull(rejected, "rejected");
        TenantId tenant = rejected.tenant();
        TabShare share = shares.findByRestaurantIdAndId(tenant.value(), rejected.tabShareId()).orElse(null);
        if (share == null) {
            return;
        }
        TabSplit split = splits.findByRestaurantIdAndId(tenant.value(), share.getSplitId()).orElse(null);
        if (split == null || !split.isLive()) {
            return;
        }
        Tab tab = tabs.lockByRestaurantIdAndId(tenant.value(), share.getTabId())
                .orElseThrow(() -> new IllegalStateException("The tab a rejected share belongs to disappeared"));
        int voided = voidUnpaidShares(tenant, split);
        if (tab.getStatus() == TabStatus.SETTLING) {
            tab.reopen(TabMoney.runningAmountDue(store.liveRoundNet(tenant, tab.getId()),
                    tab.getServiceChargeRateBp()), clock.instant());
            tabs.saveAndFlush(tab);
        }
        LOG.info("A rejected share claim voided its split plan tabNumber={} sharesVoided={}", tab.getTabNumber(),
                voided);
    }

    // ------------------------------------------------------------------------------------- the allocation

    private List<TabAllocationPlan.Share> allocate(TenantId tenant, UUID tabId, CreateSplitRequest request,
            List<TabStore.RoundLine> roundLines) {
        return switch (request.mode()) {
            case FULL -> TabAllocationPlan.fullBill(roundLines);
            case EVEN -> TabAllocationPlan.evenly(roundLines, request.shareCount());
            case ITEMS -> byItems(tenant, tabId, request.assignments(), roundLines);
            case SEATS -> bySeats(tenant, tabId, request.assignments(), roundLines);
        };
    }

    private List<TabAllocationPlan.Share> byItems(TenantId tenant, UUID tabId,
            List<AssignmentRequest> requested, List<TabStore.RoundLine> roundLines) {
        List<TabAllocationPlan.Assignment> assignments = resolve(tenant, tabId, requested, roundLines);
        int shareCount = assignments.stream().mapToInt(TabAllocationPlan.Assignment::shareIndex).max()
                .orElseThrow(() -> TabRules.unprocessable("Assign the items to at least one share.")) + 1;
        requireEveryShareUsed(assignments, shareCount);
        return TabAllocationPlan.byItems(roundLines, assignments, shareCount);
    }

    /**
     * The same assignment derived from each round's chair. A diner's round always has a chair, so the two cases
     * that arise there are two rounds from one chair, which fold into that seat's share because it is one diner
     * ordering twice, and a chair with no rounds, which gets no share at all rather than a share of nothing.
     *
     * <p>A round a cashier keyed names the table and no chair, because the counter is not a seat. A seat split of
     * a tab that holds one of those rounds is refused: its units belong to no chair, so they would land in a share
     * with no label and nobody at the table could say whose it was. The other three modes are unaffected, and the
     * refusal names the two that do work.
     */
    private List<TabAllocationPlan.Share> bySeats(TenantId tenant, UUID tabId, List<AssignmentRequest> requested,
            List<TabStore.RoundLine> roundLines) {
        if (roundLines.stream().anyMatch(line -> line.chairId() == null)) {
            throw TabRules.unprocessable("This tab has a round with no seat, so split it by item or evenly.");
        }
        Set<UUID> chairs = new LinkedHashSet<>();
        roundLines.forEach(line -> chairs.add(line.chairId()));
        List<UUID> chairIds = List.copyOf(chairs);
        Map<UUID, Integer> shareByChair = new HashMap<>();
        List<String> labels = new ArrayList<>(chairIds.size());
        for (int index = 0; index < chairIds.size(); index++) {
            shareByChair.put(chairIds.get(index), index);
            UUID chairId = chairIds.get(index);
            labels.add(roundLines.stream().filter(line -> chairId.equals(line.chairId())).findFirst()
                    .map(TabStore.RoundLine::chairLabel).orElse("Seat " + (index + 1)));
        }
        List<TabAllocationPlan.Assignment> assignments;
        if (requested == null || requested.isEmpty()) {
            // The seats answer the assignment themselves: every unit of a round goes to the chair that ordered it.
            assignments = new ArrayList<>(roundLines.size());
            for (TabStore.RoundLine line : roundLines) {
                assignments.add(new TabAllocationPlan.Assignment(line.orderId(), line.orderItemId(),
                        line.quantity(), shareByChair.get(line.chairId())));
            }
        } else {
            assignments = resolve(tenant, tabId, requested, roundLines);
        }
        requireEveryShareUsed(assignments, chairIds.size());
        return TabAllocationPlan.withChairs(
                TabAllocationPlan.byItems(roundLines, assignments, chairIds.size()), chairIds, labels);
    }

    /**
     * Turns the diners' assignment into one keyed by stored line, refusing anything that does not cover every live
     * unit exactly once: an unassigned unit would be food nobody pays for, and a doubly assigned one would be food
     * paid for twice.
     */
    private List<TabAllocationPlan.Assignment> resolve(TenantId tenant, UUID tabId,
            List<AssignmentRequest> requested, List<TabStore.RoundLine> roundLines) {
        Map<UUID, UUID> orderByPublicId = new HashMap<>();
        store.rounds(tenant, tabId).forEach(round -> orderByPublicId.put(round.publicId(), round.orderId()));
        Map<UUID, TabStore.RoundLine> byItem = new LinkedHashMap<>();
        roundLines.forEach(line -> byItem.put(line.orderItemId(), line));

        List<TabAllocationPlan.Assignment> assignments = new ArrayList<>(requested.size());
        Map<UUID, Integer> assignedByItem = new LinkedHashMap<>();
        for (AssignmentRequest entry : requested) {
            UUID orderId = orderByPublicId.get(entry.roundPublicId());
            TabStore.RoundLine line = byItem.get(entry.orderItemId());
            if (orderId == null || line == null || !line.orderId().equals(orderId)) {
                throw TabRules.unprocessable("One of the assigned items is not on this tab any more.");
            }
            assignedByItem.merge(entry.orderItemId(), entry.quantity(), Integer::sum);
            assignments.add(new TabAllocationPlan.Assignment(orderId, entry.orderItemId(), entry.quantity(),
                    entry.shareIndex()));
        }
        for (TabStore.RoundLine line : roundLines) {
            int assigned = assignedByItem.getOrDefault(line.orderItemId(), 0);
            if (assigned != line.quantity()) {
                throw TabRules.unprocessable(("Assign every item exactly once: %s has %d of %d units "
                        + "assigned.").formatted(line.productName(), assigned, line.quantity()));
            }
        }
        return List.copyOf(assignments);
    }

    private static void requireEveryShareUsed(List<TabAllocationPlan.Assignment> assignments, int shareCount) {
        Set<Integer> used = new LinkedHashSet<>();
        assignments.forEach(assignment -> used.add(assignment.shareIndex()));
        for (int index = 0; index < shareCount; index++) {
            if (!used.contains(index)) {
                throw TabRules.unprocessable("Every share must pay for something. Share %d has no items."
                        .formatted(index + 1));
            }
        }
    }

    // ---------------------------------------------------------------------------------------- the pricing

    /** One share's money and, when it carries a claim, the decision that priced it. */
    private record Priced(TabAllocationPlan.Share share, StatutoryCalculation calculation,
            DiscountSelection selection, ShareClaimRequest claim) {

        long payableCentavos() {
            return calculation.payableCentavos();
        }

        long merchantDiscountCentavos() {
            return calculation.merchantDiscountCentavos();
        }
    }

    private Priced price(TenantId tenant, TabAllocationPlan.Share share, ShareClaimRequest claim,
            List<TabStore.Footprint> footprints) {
        boolean claimed = claim != null && claim.shareIndex() == share.shareIndex();
        if (!claimed) {
            MerchantAdjustment merchant = MerchantAdjustment.alreadyDeducted(
                    share.merchantDiscountCentavos() == 0 ? null : PromotionPolicy.VERSION,
                    share.merchantDiscountCentavos());
            return new Priced(share, discounts.priceRegularShare(tenant,
                    TabShareFactsBuilder.netLines(share), merchant), null, null);
        }
        DiscountSelection selection;
        try {
            selection = discounts.priceClaimedShare(tenant, TabShareFactsBuilder.facts(share, footprints),
                    claim.type(), claim.preference());
        } catch (UnlawfulDiscountPreferenceException refused) {
            // The one lawful refusal of this request: the payer asked to keep today's deal while it costs them
            // more than the statutory benefit on their own consumption.
            LOG.info("Discount preference refused on a share merchantPayableCentavos={} "
                            + "statutoryPayableCentavos={}", refused.merchantPayableCentavos(),
                    refused.statutoryPayableCentavos());
            throw TabRules.unprocessable(("Keeping today's deal would cost more than the discount this share "
                    + "qualifies for, which is PHP %s. Choose the statutory discount, or let us pick the better "
                    + "one.").formatted(pesos(refused.statutoryPayableCentavos())));
        }
        return new Priced(share, selection.selected(), selection, claim);
    }

    /**
     * Writes the calculation, and the claim and decision behind it, then points the share at them.
     *
     * @return where the share's claim stands, or null for a share that carries none
     */
    private StatutoryClaimStatus record(TenantId tenant, TabShare share, Priced priced,
            CounterAttestation attestation) {
        String policyVersion = priced.share().merchantDiscountCentavos() == 0 ? null : PromotionPolicy.VERSION;
        if (priced.selection() == null) {
            UUID snapshotId = discounts.recordRegularShareCalculation(tenant, share.getId(),
                    priced.calculation(), policyVersion);
            share.attachCalculation(snapshotId, null, clock.instant());
            shares.saveAndFlush(share);
            return null;
        }
        {
            ShareClaimRequest claim = priced.claim();
            StatutoryDiscountService.ClaimedShare recorded = discounts.recordClaimedShareCalculation(tenant,
                    share.getId(), priced.selection(),
                    new StatutoryDiscountService.ClaimEvidence(claim.type(), claim.preference(),
                            claim.customerName(), claim.idType(), claim.idReference(),
                            consentOf(claim, attestation)),
                    policyVersion);
            share.attachCalculation(recorded.snapshotId(), recorded.claimId(), clock.instant());
            LOG.info("A claimed share was priced from one selected candidate selectedOption={} shareIndex={}",
                    priced.selection().selectedOption() == DiscountSelectionOption.STATUTORY ? "STATUTORY"
                            : "MERCHANT", share.getShareIndex());
            shares.saveAndFlush(share);
            return recorded.status();
        }
    }

    // -------------------------------------------------------------------------------------- the body rules

    private static void requireShape(CreateSplitRequest request) {
        boolean even = request.mode() == TabSplitMode.EVEN;
        if (even != (request.shareCount() != null)) {
            throw TabRules.invalid("shareCount is required for an even split and forbidden otherwise.");
        }
        boolean assigned = request.assignments() != null && !request.assignments().isEmpty();
        if (request.mode() == TabSplitMode.ITEMS && !assigned) {
            throw TabRules.invalid("assignments is required when the bill is split by item.");
        }
        if ((request.mode() == TabSplitMode.FULL || even) && assigned) {
            throw TabRules.invalid("assignments is only used when the bill is split by item or by seat.");
        }
        if (request.statutoryClaim() != null && even
                && request.statutoryClaim().shareIndex() >= request.shareCount()) {
            throw TabRules.unprocessable("The statutory claim names a share this split does not have.");
        }
    }

    /** Whole centavos as pesos, for the one refusal that names an amount. Exact, so no rounding is introduced. */
    private static String pesos(long centavos) {
        return BigDecimal.valueOf(centavos).movePointLeft(2).toPlainString();
    }

    /**
     * The claimant's acknowledgement, with the channel derived from who prepared the plan rather than from the
     * body: a diner's own tick on their phone names nobody, and a cashier's attestation at the counter always
     * names the cashier who made it. A null consent travels through as null, because whether an unacknowledged
     * claim is pre-program or a refusal is the restaurant's cutoff to decide, and that decision lives in one
     * place.
     */
    private static StatutoryDiscountService.ClaimConsent consentOf(ShareClaimRequest claim,
            CounterAttestation attestation) {
        TabRequests.ShareClaimConsentRequest consent = claim.consent();
        if (consent == null) {
            return null;
        }
        boolean counter = attestation != null;
        return new StatutoryDiscountService.ClaimConsent(consent.noticeVersion(),
                Boolean.TRUE.equals(consent.acknowledged()),
                counter ? ClaimConsentChannel.COUNTER_STAFF : ClaimConsentChannel.DINER_DEVICE,
                counter ? attestation.staffUserId() : null);
    }

    /** The claim a share made, as a diner may read it: never the holder's name. */
    PublicOrderView.StatutoryClaim claimOf(TenantId tenant, UUID shareId) {
        return views.claimOf(tenant, shareId);
    }
}
