package ph.quickdish.api.tab;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The one place a share's money changes a tab, and the only write side of this feature another feature may reach.
 * It mirrors {@code OrderPaymentRelease}, including {@link Propagation#MANDATORY}: the payment becomes {@code PAID}
 * in the same transaction as the share and the tab, so the three can never disagree.
 *
 * <p>The closing decision — "is this bill now fully paid?" — is made while holding {@code select ... for update} on
 * the tab row, and the paid total is <strong>recomputed</strong> from the share rows rather than incremented from a
 * value a caller read earlier. That is what lets two diners pay two shares at the same moment without contending:
 * each has its own payment row, its own provider session and its own lease, and the only thing they share is this
 * decision, which is serialised on one row.
 *
 * <p>The lock order of this product is extended to refund row, then payment, then <strong>tab</strong>, then order.
 * Nothing that holds a tab lock ever reaches back for a payment, which is what keeps that statement a statement.
 *
 * <p>{@link #release} takes the share's <strong>whole</strong> amount due, never one tender's share of it. Since a
 * share may be settled across several tenders, its callers record each one against
 * {@code payment.SettlementLedger} first and reach this only when the allocations have reached the amount due; a
 * part-paid share stays payable. The amount check below is what makes that a rule rather than a convention: a
 * caller that released on one partial tender would be answered {@link Result#AMOUNT_MISMATCH} and change nothing.
 */
@Service
public class TabPaymentRelease {

    private static final Logger LOG = LoggerFactory.getLogger(TabPaymentRelease.class);

    /** What happened to the share. Only {@link #RELEASED} changed anything. */
    public enum Result {
        /** The share is paid, and the tab closed if its shares now sum to the amount due. */
        RELEASED,
        /** This restaurant has no such share. */
        SHARE_NOT_FOUND,
        /** The provider's reference is not this share's payment reference. */
        REFERENCE_MISMATCH,
        /** The amount paid is not this share's amount due. */
        AMOUNT_MISMATCH,
        /** The share is already paid, which a repeated event is. */
        ALREADY_PAID,
        /** The share was voided, so money arrived for a part of a bill nobody owes. */
        SHARE_NOT_PAYABLE,
        /** Paying this share would take the tab past its amount due. Nothing was changed. */
        OVERPAYMENT
    }

    private final TabRepository tabs;
    private final TabShareRepository shares;
    private final TabSplitRepository splits;
    private final TabStore store;
    private final Clock clock;

    TabPaymentRelease(TabRepository tabs, TabShareRepository shares, TabSplitRepository splits, TabStore store,
            Clock clock) {
        this.tabs = tabs;
        this.shares = shares;
        this.splits = splits;
        this.store = store;
        this.clock = clock;
    }

    /**
     * A verified provider event settled one share.
     *
     * @param reference the reference the provider reported; must equal the share's own payment reference
     * @param paidCentavos the amount the provider reported; must equal the share's amount due
     * @throws org.springframework.transaction.IllegalTransactionStateException when no transaction is active
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Result release(TenantId tenant, UUID shareId, String reference, long paidCentavos) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        Objects.requireNonNull(reference, "reference");
        TabShare share = shares.lockByRestaurantIdAndId(tenant.value(), shareId).orElse(null);
        if (share == null) {
            return Result.SHARE_NOT_FOUND;
        }
        if (!share.getPaymentReference().equals(reference)) {
            return Result.REFERENCE_MISMATCH;
        }
        if (share.getAmountDueCentavos() != paidCentavos) {
            return Result.AMOUNT_MISMATCH;
        }
        if (share.getStatus() == TabShareStatus.PAID) {
            return Result.ALREADY_PAID;
        }
        if (share.getStatus() == TabShareStatus.VOID) {
            return Result.SHARE_NOT_PAYABLE;
        }
        Tab tab = tabs.lockByRestaurantIdAndId(tenant.value(), share.getTabId())
                .orElseThrow(() -> new IllegalStateException("The tab a share belongs to disappeared"));
        Instant now = clock.instant();
        // The paid total this share would make, computed before it is marked: the sum of the tab's already paid
        // shares plus this one. Deciding first is what makes the refusal below change nothing at all — marking the
        // share and then refusing would leave a PAID share the tab's paid_centavos does not account for, which the
        // deferred reconcile trigger raises on at COMMIT, so the inbox row could never record the refusal.
        long paid = store.paidShareTotal(tenant, tab.getId()) + share.getAmountDueCentavos();
        if (paid > tab.getAmountDueCentavos()) {
            // The database would refuse this anyway; refusing here keeps the inbox row's code honest and leaves
            // every row exactly as it was for an operator to look at.
            LOG.error("A tab share would overpay its bill tabNumber={} paidCentavos={} amountDueCentavos={}",
                    tab.getTabNumber(), paid, tab.getAmountDueCentavos());
            return Result.OVERPAYMENT;
        }
        share.markPaid(now);
        shares.saveAndFlush(share);
        tab.recordPaid(paid, now);
        long planned = splits.findLiveByRestaurantIdAndTabId(tenant.value(), tab.getId())
                .map(TabSplit::getAmountDueCentavos)
                .orElse(tab.getAmountDueCentavos());
        if (paid >= planned) {
            tab.close(TabCloseReason.PAID, null, 0, now);
            LOG.info("Tab settled in full tabNumber={} paidCentavos={}", tab.getTabNumber(), paid);
        }
        tabs.saveAndFlush(tab);
        LOG.info("Tab share paid tabNumber={} shareIndex={} amountCentavos={}", tab.getTabNumber(),
                share.getShareIndex(), paidCentavos);
        return Result.RELEASED;
    }

    /**
     * A share a promotion covered completely, confirmed without a provider call. It mirrors the zero-pay order
     * release: no payment row is created, because the amount check would refuse a zero one, and the share settles
     * on its own calculation.
     *
     * <p>Unlike {@link #release} it opens its own transaction, because the payment start that calls it holds none:
     * a provider call must never be made inside one, and this is the branch that makes no provider call at all.
     */
    @Transactional
    public Result confirmFree(TenantId tenant, UUID shareId, String reference) {
        return release(tenant, shareId, reference, 0);
    }

    /**
     * A hosted checkout session now exists for this share, so a diner is at the provider's page. Nothing about the
     * tab's money changes: only a verified webhook marks a share paid. It opens a short transaction of its own,
     * for the same reason: the caller is between two provider calls and holds none.
     *
     * @return false when the share is no longer payable, which the payment start reports as a refusal
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markPaying(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        TabShare share = shares.lockByRestaurantIdAndId(tenant.value(), shareId).orElse(null);
        if (share == null || !share.getStatus().isPayable()) {
            return false;
        }
        share.startPaying(clock.instant());
        shares.saveAndFlush(share);
        return true;
    }

    /**
     * The share's checkout was closed unpaid, by the expiry pass or by the reconciliation one. A paid share is
     * never touched, so this is safe to repeat.
     *
     * @return true when this call voided the share
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean voidUnpaidShare(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        TabShare share = shares.lockByRestaurantIdAndId(tenant.value(), shareId).orElse(null);
        if (share == null || !share.getStatus().isPayable()) {
            return false;
        }
        share.markVoid(clock.instant());
        shares.saveAndFlush(share);
        LOG.info("Tab share closed unpaid shareIndex={}", share.getShareIndex());
        return true;
    }

    /**
     * A round of an open tab was cancelled, so the bill is smaller by exactly that round. The running total is
     * recomputed from the live rounds under the tab's own lock; a settling tab's total is frozen by its plan and
     * is left alone, which is also why a round covered by a paid share cannot be cancelled at all.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void roundCancelled(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        store.tabOfRound(tenant, orderId).ifPresent(tabId -> tabs
                .lockByRestaurantIdAndId(tenant.value(), tabId)
                .filter(tab -> tab.getStatus() == TabStatus.OPEN)
                .ifPresent(tab -> {
                    long net = store.liveRoundNet(tenant, tabId);
                    tab.recordRunningTotal(TabMoney.runningAmountDue(net, tab.getServiceChargeRateBp()),
                            clock.instant());
                    tabs.saveAndFlush(tab);
                    LOG.info("Tab running total recomputed after a cancelled round tabNumber={}",
                            tab.getTabNumber());
                }));
    }
}
