package ph.quickdish.api.payment;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The arithmetic of a bill: what it owes, what has been tendered against it, and what is left. It is the one place
 * a payment is allowed to change either figure, which is what makes "a bill can never be settled for more than it
 * owes" a statement about the product rather than about one code path.
 *
 * <p>Every method runs inside the caller's transaction, which {@link Propagation#MANDATORY} enforces: a tender and
 * the allocation that records it are one decision, and an allocation written in its own transaction could outlive
 * a tender that rolled back. {@link #lockForOrder} and {@link #lockForShare} take the bill's row lock and hold it
 * to commit, so two cashiers tendering against the same bill serialise on it; the lock is taken before the payment
 * row, which keeps the product's one global lock order — refund row, then payment, then order — intact, because a
 * settlement is read before any of the three.
 *
 * <p>Overpayment is refused here and made unrepresentable by the database: the stored figures carry a CHECK that
 * the settled amount lies between zero and the amount due, so even a caller that skipped this service could not
 * store a bill paid twice.
 */
@Service
public class SettlementLedger {

    private static final Logger LOG = LoggerFactory.getLogger(SettlementLedger.class);

    /**
     * A bill as the rest of the application reads it.
     *
     * @param settlementId the settlement row, for an allocation that has already resolved its subject
     * @param remainingCentavos what is still owed, in whole centavos; never negative
     * @param settled whether the allocations have reached the amount due, which is when the subject is released
     */
    public record Balance(UUID settlementId, long amountDueCentavos, long settledCentavos,
            long remainingCentavos, boolean settled) {
    }

    private final SubjectSettlementRepository settlements;

    SettlementLedger(SubjectSettlementRepository settlements) {
        this.settlements = settlements;
    }

    /**
     * Records what a new order owes, in the transaction that created it. A bill that owes nothing is recorded
     * already settled, because a subject whose amount due is zero is released with no payment at all.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Balance openForOrder(TenantId tenant, UUID orderId, long amountDueCentavos, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return settlements.findByRestaurantIdAndOrderId(tenant.value(), orderId)
                .map(SettlementLedger::balanceOf)
                .orElseGet(() -> balanceOf(settlements.saveAndFlush(
                        SubjectSettlement.forOrder(tenant, orderId, amountDueCentavos, now))));
    }

    /** Records what one share of a split bill owes, in the transaction that froze the split plan. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Balance openForShare(TenantId tenant, UUID tabShareId, long amountDueCentavos, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tabShareId, "tabShareId");
        return settlements.findByRestaurantIdAndTabShareId(tenant.value(), tabShareId)
                .map(SettlementLedger::balanceOf)
                .orElseGet(() -> balanceOf(settlements.saveAndFlush(
                        SubjectSettlement.forShare(tenant, tabShareId, amountDueCentavos, now))));
    }

    /**
     * The order's bill, locked, opening it against the amount currently frozen on the order when there is none.
     *
     * <p>{@code V42} built {@code subject_settlements} empty: no order or share that existed when the ledger
     * arrived has a row, so an absent row means "this bill predates the ledger" rather than "this bill does not
     * exist". Such a bill is opened here, at its first tender, which is the first moment anything needs it. A row
     * that is already there wins, and a frozen amount that disagrees with the order's is refused rather than
     * quietly re-based: the two disagreeing is exactly the case {@code cash-amount-changed} exists for.
     *
     * @param amountDueCentavos the amount due as the order's frozen calculation now states it
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409 cash-amount-changed} when the bill was
     *         opened against a different amount
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Balance lockOrOpenForOrder(TenantId tenant, UUID orderId, long amountDueCentavos, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return settlements.lockByRestaurantIdAndOrderId(tenant.value(), orderId)
                .map(settlement -> agreed(settlement, amountDueCentavos))
                .orElseGet(() -> balanceOf(settlements.saveAndFlush(
                        SubjectSettlement.forOrder(tenant, orderId, amountDueCentavos, now))));
    }

    /** The same for one share of a split bill, whose amount the split plan froze. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Balance lockOrOpenForShare(TenantId tenant, UUID tabShareId, long amountDueCentavos, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tabShareId, "tabShareId");
        return settlements.lockByRestaurantIdAndTabShareId(tenant.value(), tabShareId)
                .map(settlement -> agreed(settlement, amountDueCentavos))
                .orElseGet(() -> balanceOf(settlements.saveAndFlush(
                        SubjectSettlement.forShare(tenant, tabShareId, amountDueCentavos, now))));
    }

    private static Balance agreed(SubjectSettlement settlement, long amountDueCentavos) {
        if (settlement.getAmountDueCentavos() != amountDueCentavos) {
            LOG.warn("A bill's frozen amount no longer matches its subject's");
            throw CashRules.amountChanged(settlement.getAmountDueCentavos());
        }
        return balanceOf(settlement);
    }

    /**
     * The order's bill, locked for the rest of the caller's transaction.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when this restaurant has no settlement
     *         for that order
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Balance lockForOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return settlements.lockByRestaurantIdAndOrderId(tenant.value(), orderId)
                .map(SettlementLedger::balanceOf)
                .orElseThrow(CashRules::notFound);
    }

    /**
     * The share's bill, locked for the rest of the caller's transaction.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} when this restaurant has no settlement
     *         for that share
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Balance lockForShare(TenantId tenant, UUID tabShareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tabShareId, "tabShareId");
        return settlements.lockByRestaurantIdAndTabShareId(tenant.value(), tabShareId)
                .map(SettlementLedger::balanceOf)
                .orElseThrow(CashRules::notFound);
    }

    /**
     * Adds one tender to a bill and answers with the bill as it now stands. The caller must already hold the
     * settlement's lock from {@link #lockForOrder} or {@link #lockForShare}, which is what makes the balance it
     * checked still true.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409 overpayment-refused} when the allocation
     *         is more than the bill still owes
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Balance addAllocation(TenantId tenant, UUID settlementId, long amountCentavos, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(settlementId, "settlementId");
        if (amountCentavos <= 0) {
            throw CashRules.tenderInvalid("An allocation has to be at least PHP 0.01.");
        }
        SubjectSettlement settlement = settlements.lockByRestaurantIdAndId(tenant.value(), settlementId)
                .orElseThrow(CashRules::notFound);
        if (amountCentavos > settlement.remainingCentavos()) {
            LOG.info("Allocation refused: it is more than the bill still owes");
            throw CashRules.overpaymentRefused(settlement.remainingCentavos());
        }
        settlement.allocate(amountCentavos, now);
        return balanceOf(settlements.saveAndFlush(settlement));
    }

    /** The order's bill, locked, or empty when it has none because it predates the ledger. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Balance> lockIfPresentForOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return settlements.lockByRestaurantIdAndOrderId(tenant.value(), orderId)
                .map(SettlementLedger::balanceOf);
    }

    /** The share's bill, locked, or empty when it has none. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Balance> lockIfPresentForShare(TenantId tenant, UUID tabShareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tabShareId, "tabShareId");
        return settlements.lockByRestaurantIdAndTabShareId(tenant.value(), tabShareId)
                .map(SettlementLedger::balanceOf);
    }

    /**
     * {@link #addAllocation} for a caller that has to record a refusal rather than raise one: the webhook settler
     * stores an outcome on the inbox row, and a thrown refusal there would be read as "try again" for ever.
     *
     * @return the bill as it now stands, or empty when the allocation would take it past what it owes
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Balance> tryAddAllocation(TenantId tenant, UUID settlementId, long amountCentavos,
            Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(settlementId, "settlementId");
        SubjectSettlement settlement = settlements.lockByRestaurantIdAndId(tenant.value(), settlementId)
                .orElseThrow(CashRules::notFound);
        if (amountCentavos <= 0 || amountCentavos > settlement.remainingCentavos()) {
            LOG.error("An allocation was refused: it is more than the bill still owes");
            return Optional.empty();
        }
        settlement.allocate(amountCentavos, now);
        return Optional.of(balanceOf(settlements.saveAndFlush(settlement)));
    }

    /** The order's bill without a lock, for a read. Empty when the order has no settlement row. */
    @Transactional(readOnly = true)
    public Optional<Balance> findForOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return settlements.findByRestaurantIdAndOrderId(tenant.value(), orderId)
                .map(SettlementLedger::balanceOf);
    }

    /** The share's bill without a lock, for a read. Empty when the share has no settlement row. */
    @Transactional(readOnly = true)
    public Optional<Balance> findForShare(TenantId tenant, UUID tabShareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tabShareId, "tabShareId");
        return settlements.findByRestaurantIdAndTabShareId(tenant.value(), tabShareId)
                .map(SettlementLedger::balanceOf);
    }

    private static Balance balanceOf(SubjectSettlement settlement) {
        return new Balance(settlement.getId(), settlement.getAmountDueCentavos(),
                settlement.getSettledCentavos(), settlement.remainingCentavos(),
                settlement.getStatus() == SettlementStatus.SETTLED);
    }
}
