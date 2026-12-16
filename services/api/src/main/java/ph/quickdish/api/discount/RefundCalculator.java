package ph.quickdish.api.discount;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * Prices one refund of one order as the difference between two exact calculation snapshots: the order's previous
 * remainder and the new one this refund leaves behind. Successive differences telescope, so an order's refunds
 * plus its remaining payable always add up to what the diner was charged, however the refunds were split.
 *
 * <p>It is pure: no I/O, no Spring, no mutable state, no {@code BigDecimal} and no floating point. Every amount is
 * whole centavos in {@code long}, and every rounding goes through {@link #allocate(long, long, long)}. The
 * statutory arithmetic itself is the unmodified {@link StatutoryDiscountCalculator}, reached through
 * {@link BestEligibleDiscountSelector#candidates(SelectionFacts, StatutoryClaimType,
 * BestEligibleDiscountSelector.Classification)}, so a refund is priced by the same rules as the sale and never
 * re-decides between the merchant and statutory options.
 *
 * <h2>The two bounds this arithmetic needs, which it does not itself enforce</h2>
 *
 * <p>{@link #allocate(long, long, long)} multiplies its two operands together with a factor of two, and the two
 * operands are <strong>not</strong> both payable-sized: an amount-mode share is a payable-sized amount times a
 * <em>gross</em>-sized component ({@code prev.merchant}, {@code prev.vat_exempt} and {@code prev.discount} are
 * each bounded by the gross, not the payable), and the per-line rule multiplies a payable-sized refund amount by a
 * gross-sized cumulative line gross. The arithmetic therefore stays inside {@code long} only when both the charged
 * payable and the charged gross are bounded, which is why the service layer refuses an order on
 * <strong>two</strong> properties, {@code quickdish.refund.max-order-payable} and
 * {@code quickdish.refund.max-order-gross} (both at most 2,000,000,000 centavos, so
 * {@code 2 x payable x gross <= 8e18 < Long.MAX_VALUE}). A promotion may discount up to 100 percent
 * ({@code promotion_revisions_percentage_valid}), so neither bound implies the other: a 10^10-centavo gross with a
 * 95 percent campaign has a payable of a few hundred million and would pass a payable-only guard while the product
 * overflows. That guard is {@code RefundRules}' job, and the {@code multiplyExact} calls here are only a backstop
 * for a future change to those bounds.
 */
public final class RefundCalculator {

    private final BestEligibleDiscountSelector selector;

    RefundCalculator(BestEligibleDiscountSelector selector) {
        this.selector = Objects.requireNonNull(selector, "selector");
    }

    /**
     * {@code round_half_up(x * n / d)} in {@code long} arithmetic: no {@code BigDecimal}, no {@code double}, no
     * rounding mode to get wrong. A cumulative share is allocated from the cumulative quantity rather than per
     * refund, which makes the allocation monotone, exact at both ends and free of drift however the refunds were
     * split.
     *
     * @throws IllegalArgumentException when the denominator is not positive
     */
    public static long allocate(long x, long n, long d) {
        if (d <= 0) {
            throw new IllegalArgumentException("An allocation needs a positive denominator");
        }
        return Math.addExact(Math.multiplyExact(Math.multiplyExact(2L, x), n), d) / Math.multiplyExact(2L, d);
    }

    /**
     * The catalog gross of {@code quantity} units of a line that sold {@code soldQuantity} units for
     * {@code lineTotalCentavos}, which is {@code (L / q) x quantity}.
     *
     * @throws ApiProblemException {@code 409 refund-calculation-unavailable} when the stored line total is not a
     *         whole multiple of its quantity, so the units of a legacy row cannot be priced
     */
    public static long lineGrossCentavos(long lineTotalCentavos, int soldQuantity, int quantity) {
        if (soldQuantity < 1 || quantity < 0 || quantity > soldQuantity) {
            throw new IllegalArgumentException("A refunded quantity is between zero and the quantity sold");
        }
        if (lineTotalCentavos % soldQuantity != 0) {
            throw calculationUnavailable();
        }
        return Math.multiplyExact(lineTotalCentavos / soldQuantity, quantity);
    }

    /**
     * How one refund's own amount is divided between the lines it covers, in {@code order_items.position} order.
     * Each line's share is a difference of <strong>one</strong> cumulative allocation over the refunded grosses,
     * so the shares add up to {@code amountCentavos} exactly rather than by luck. Every gross being zero is the
     * zero-amount void of a free reward line: every share is then zero and no division is performed.
     *
     * @throws IllegalStateException when the lines are worth nothing and the refund is not
     */
    public static List<Long> lineAmountCentavos(long amountCentavos, List<Long> lineGrossCentavos) {
        Objects.requireNonNull(lineGrossCentavos, "lineGrossCentavos");
        long gross = 0;
        for (long lineGross : lineGrossCentavos) {
            gross = Math.addExact(gross, lineGross);
        }
        List<Long> amounts = new ArrayList<>(lineGrossCentavos.size());
        if (gross == 0) {
            if (amountCentavos != 0) {
                throw new IllegalStateException(
                        "line allocation: a refund of lines worth nothing cannot carry an amount");
            }
            lineGrossCentavos.forEach(lineGross -> amounts.add(0L));
            return List.copyOf(amounts);
        }
        long cumulativeGross = 0;
        long allocated = 0;
        for (long lineGross : lineGrossCentavos) {
            cumulativeGross = Math.addExact(cumulativeGross, lineGross);
            long upToHere = allocate(amountCentavos, cumulativeGross, gross);
            amounts.add(Math.subtractExact(upToHere, allocated));
            allocated = upToHere;
        }
        return List.copyOf(amounts);
    }

    /**
     * Prices one refund. The classification is computed once from the unscaled facts and reused for every
     * evaluation, so the eligible set and the superseded set stay what the diner was charged under.
     *
     * <p>Before anything else the remainder is evaluated for "nothing refunded" and compared to the charged
     * snapshot component by component. A mismatch means the stored rows, or the policy constants in this build, no
     * longer reproduce what the diner was charged, so the telescoping property does not hold for this order and no
     * refund may be priced from it.
     *
     * @param remaining units left per line position after this refund, every line present; null in amount mode
     * @param amountCentavos the refund's amount; null in line mode. A full refund passes the previous remainder's
     *        payable, which the equality branch takes exactly, so every remainder column is zero
     * @throws ApiProblemException {@code 409 refund-calculation-unavailable} when a stored line total is not a
     *         whole multiple of its quantity
     * @throws IllegalStateException when the self-check, a component bound or a remainder identity fails, which is
     *         a calculator or a stored-data fault and never the caller's input
     */
    RefundComponents price(OrderFacts order, StatutoryCalculation charged, StatutoryCalculation previous,
            StatutoryClaimType claimType, DiscountSelectionOption selectedOption,
            Map<UUID, Integer> remaining, Long amountCentavos) {
        return price(order, charged, previous, claimType, selectedOption, remaining, amountCentavos,
                TaxProfile.VAT_REGISTERED);
    }

    /**
     * The same pricing under the tax profile the sale was charged under, which is the snapshot's own frozen
     * registration and never the restaurant's current one. Without it a refund of a non-VAT order would be priced
     * with VAT stripped and would fail its own charged-reproduction check.
     */
    RefundComponents price(OrderFacts order, StatutoryCalculation charged, StatutoryCalculation previous,
            StatutoryClaimType claimType, DiscountSelectionOption selectedOption,
            Map<UUID, Integer> remaining, Long amountCentavos, TaxProfile taxProfile) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(charged, "charged");
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(selectedOption, "selectedOption");
        if ((remaining == null) == (amountCentavos == null)) {
            throw new IllegalArgumentException("A refund is priced either by its remaining lines or by its amount");
        }
        TaxProfile profile = taxProfile == null ? TaxProfile.VAT_REGISTERED : taxProfile;

        SelectionFacts chargedFacts = scale(order, nothingRefunded(order));
        BestEligibleDiscountSelector.Classification classification = selector.classification(chargedFacts);
        verifyChargedReproduction(evaluate(chargedFacts, claimType, selectedOption, classification, profile),
                charged);

        StatutoryCalculation remainder = amountCentavos == null
                ? evaluate(scale(order, refundedByPosition(order, remaining)), claimType, selectedOption,
                        classification, profile)
                : amountRemainder(previous, amountCentavos);
        return components(previous, remainder);
    }

    /**
     * Prices one refund of one share of a tab, as an amount remainder against the share's own charged snapshot.
     *
     * <p>Every share refund is priced this way — full, by amount and by line alike — and never by re-scaling the
     * share's stored lines. The reason is {@link #lineGrossCentavos}: it refuses a line whose total is not a whole
     * multiple of its quantity, and a share's portion of a line is a fraction of a unit in every mode except items
     * and seats. Rather than make the pricing mode depend on the split mode, the amount is the only thing that
     * differs between the three: a full refund takes the share's whole remaining payable, an amount refund takes
     * what was asked for, and a line refund takes the sum of the named allocation rows, which the single-share
     * restriction guarantees is a whole number of units.
     *
     * <p>What this gives up, stated plainly, is the order path's extra proof that the charged price can be rebuilt
     * from the stored lines; the share's stored snapshot is the starting point instead. The alternative is not a
     * stronger check but a refusal, because the stored lines of a fractional share cannot be re-priced at all.
     * {@link #amountRemainder} still verifies the remainder identity and every component bound before anything is
     * written and before any provider call.
     *
     * @param previous the chain head: the newest remainder of this share, or its charged snapshot
     * @throws IllegalArgumentException when the amount is outside the remaining payable
     * @throws IllegalStateException when a component bound or the remainder identity fails
     */
    RefundComponents priceShare(StatutoryCalculation previous, long amountCentavos) {
        Objects.requireNonNull(previous, "previous");
        return components(previous, amountRemainder(previous, amountCentavos));
    }

    /** The refund this move between two snapshots represents, and the remainder it leaves behind. */
    record RefundComponents(long amountCentavos, long grossCentavos, long merchantDiscountCentavos,
            long vatExemptCentavos, long statutoryDiscountCentavos, StatutoryCalculation remainder) {
    }

    /** The candidate the order's stored selection named, never a fresh decision. */
    private StatutoryCalculation evaluate(SelectionFacts facts, StatutoryClaimType claimType,
            DiscountSelectionOption selectedOption, BestEligibleDiscountSelector.Classification classification,
            TaxProfile profile) {
        BestEligibleDiscountSelector.Candidates candidates = selector.candidates(facts, claimType, classification,
                profile);
        return selectedOption == DiscountSelectionOption.STATUTORY ? candidates.statutory()
                : candidates.merchant();
    }

    /**
     * The order's priced facts scaled to the units it still has, which is the only new arithmetic a line-mode
     * refund performs. The classification flags are copied unchanged, a line total is its exact unit amount times
     * the units left, and a line's adjustments are each scaled from the cumulative refunded quantity and then
     * reconciled so that their sum is exactly what that line keeps.
     */
    private static SelectionFacts scale(OrderFacts order, Map<Integer, Integer> refundedByPosition) {
        List<SelectionInput.SelectionAdjustment> adjustments = order.facts().adjustments();
        Map<Integer, Integer> sold = order.keys().quantityByPosition();
        long[] scaled = new long[adjustments.size()];
        Map<Integer, List<Integer>> byLine = new LinkedHashMap<>();
        for (int index = 0; index < adjustments.size(); index++) {
            SelectionInput.SelectionAdjustment adjustment = adjustments.get(index);
            int quantity = soldQuantity(sold, adjustment.linePosition());
            int refunded = refunded(refundedByPosition, adjustment.linePosition());
            scaled[index] = Math.subtractExact(adjustment.discountCentavos(),
                    allocate(adjustment.discountCentavos(), refunded, quantity));
            byLine.computeIfAbsent(adjustment.linePosition(), position -> new ArrayList<>()).add(index);
        }

        List<SelectionInput.SelectionLine> lines = new ArrayList<>(order.facts().lines().size());
        for (SelectionInput.SelectionLine line : order.facts().lines()) {
            int quantity = soldQuantity(sold, line.position());
            int refunded = refunded(refundedByPosition, line.position());
            long lineTotal = lineGrossCentavos(line.lineTotalCentavos(), quantity, quantity - refunded);
            List<Integer> indexes = byLine.getOrDefault(line.position(), List.of());
            reconcileToLineTarget(adjustments, scaled, indexes, lineTarget(adjustments, indexes, refunded,
                    quantity), lineTotal);
            long merchantDiscount = 0;
            for (int index : indexes) {
                merchantDiscount = Math.addExact(merchantDiscount, scaled[index]);
            }
            lines.add(new SelectionInput.SelectionLine(line.position(), lineTotal, merchantDiscount,
                    line.taxTreatment(), line.statutoryDiscountEligible(), line.promotionRewardLine(),
                    line.bundleLine()));
        }

        List<SelectionInput.SelectionAdjustment> scaledAdjustments = new ArrayList<>(adjustments.size());
        Map<UUID, Long> discountByApplication = new LinkedHashMap<>();
        for (int index = 0; index < adjustments.size(); index++) {
            SelectionInput.SelectionAdjustment adjustment = adjustments.get(index);
            scaledAdjustments.add(new SelectionInput.SelectionAdjustment(adjustment.applicationId(),
                    adjustment.linePosition(), scaled[index]));
            discountByApplication.merge(adjustment.applicationId(), scaled[index], Math::addExact);
        }
        List<SelectionInput.SelectionApplication> applications =
                new ArrayList<>(order.facts().applications().size());
        for (SelectionInput.SelectionApplication application : order.facts().applications()) {
            applications.add(new SelectionInput.SelectionApplication(application.applicationId(),
                    application.promotionType(),
                    discountByApplication.getOrDefault(application.applicationId(), 0L)));
        }
        return new SelectionFacts(lines, applications, scaledAdjustments);
    }

    /**
     * What a line's scaled adjustments must add up to: its charged discount scaled by <strong>one</strong>
     * allocation, rather than by one per adjustment. It is never more than the line's own scaled total, because
     * the charged discount is never more than the charged line total and both are scaled the same way.
     */
    private static long lineTarget(List<SelectionInput.SelectionAdjustment> adjustments, List<Integer> indexes,
            int refunded, int quantity) {
        long charged = 0;
        for (int index : indexes) {
            charged = Math.addExact(charged, adjustments.get(index).discountCentavos());
        }
        return Math.subtractExact(charged, allocate(charged, refunded, quantity));
    }

    /**
     * Brings a line's scaled adjustments to exactly what that line keeps. One line can carry several adjustments,
     * each rounded on its own, and the roundings can together keep more than the line does — which would make the
     * line's net negative — or less, which would leave a fully discounted line owing a centavo nobody was charged.
     * Both are the same fault and both are corrected here, against the line's own single-allocation target: a
     * surplus comes off the largest scaled adjustment first and a shortfall goes on the largest one with room
     * left, ties broken by application id, so the result is deterministic and independent of the order the
     * adjustments arrived in. Neither move can exceed half a centavo per adjustment.
     */
    private static void reconcileToLineTarget(List<SelectionInput.SelectionAdjustment> adjustments, long[] scaled,
            List<Integer> indexes, long targetCentavos, long lineTotalCentavos) {
        if (targetCentavos > lineTotalCentavos) {
            throw new IllegalStateException("scaled adjustment target: a line keeps more than it is worth");
        }
        long total = 0;
        for (int index : indexes) {
            total = Math.addExact(total, scaled[index]);
        }
        long difference = Math.subtractExact(total, targetCentavos);
        if (difference == 0) {
            return;
        }
        if (Math.multiplyExact(2L, Math.abs(difference)) > indexes.size()) {
            throw new IllegalStateException("scaled adjustment target: the difference is larger than the roundings");
        }
        List<Integer> largestFirst = new ArrayList<>(indexes);
        largestFirst.sort(Comparator.comparingLong((Integer index) -> -scaled[index])
                .thenComparing(index -> adjustments.get(index).applicationId()));
        for (int index : largestFirst) {
            if (difference == 0) {
                break;
            }
            if (difference > 0) {
                long taken = Math.min(difference, scaled[index]);
                scaled[index] -= taken;
                difference -= taken;
            } else {
                long room = Math.subtractExact(adjustments.get(index).discountCentavos(), scaled[index]);
                long given = Math.min(-difference, Math.max(room, 0));
                scaled[index] += given;
                difference += given;
            }
        }
        if (difference != 0) {
            throw new IllegalStateException("scaled adjustment target: the difference could not be settled");
        }
    }

    /**
     * The remainder of an amount-mode refund: an exact record of what is still owed rather than a re-pricing of a
     * smaller order. Each of the three statutory and merchant components is prorated, the gross follows from them
     * so the refund row's own identity is exact, and {@code eligible_base} and {@code non_eligible} are derived
     * last so the two identities the database and the calculator rely on hold by construction. The statutory
     * discount is deliberately not re-derived from the new base: the refunds only telescope if each remainder's
     * discount is the previous one minus what went back.
     */
    private static StatutoryCalculation amountRemainder(StatutoryCalculation previous, long amountCentavos) {
        if (amountCentavos < 0 || amountCentavos > previous.payableCentavos()) {
            throw new IllegalArgumentException("A refund amount is between zero and the remaining payable");
        }
        if (amountCentavos == previous.payableCentavos()) {
            return new StatutoryCalculation(0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        long payable = previous.payableCentavos();
        long merchantDelta = allocate(previous.merchantDiscountCentavos(), amountCentavos, payable);
        long vatDelta = allocate(previous.vatExemptCentavos(), amountCentavos, payable);
        long statutoryDelta = allocate(previous.discountCentavos(), amountCentavos, payable);
        long grossDelta = Math.addExact(amountCentavos,
                Math.addExact(merchantDelta, Math.addExact(vatDelta, statutoryDelta)));
        requireWithin("gross", grossDelta, previous.grossCentavos());
        requireWithin("merchant_discount", merchantDelta, previous.merchantDiscountCentavos());
        requireWithin("vat_exempt", vatDelta, previous.vatExemptCentavos());
        requireWithin("discount", statutoryDelta, previous.discountCentavos());

        long gross = Math.subtractExact(previous.grossCentavos(), grossDelta);
        long merchantDiscount = Math.subtractExact(previous.merchantDiscountCentavos(), merchantDelta);
        long vatExempt = Math.subtractExact(previous.vatExemptCentavos(), vatDelta);
        long discount = Math.subtractExact(previous.discountCentavos(), statutoryDelta);
        long postPromotionGross = Math.subtractExact(gross, merchantDiscount);
        long eligibleGross = Math.subtractExact(previous.eligibleGrossCentavos(),
                allocate(previous.eligibleGrossCentavos(), amountCentavos, payable));
        if (eligibleGross > postPromotionGross) {
            if (Math.subtractExact(eligibleGross, postPromotionGross) > 1) {
                throw new IllegalStateException(
                        "eligible gross clamp: the eligible amount is above the post-promotion gross");
            }
            eligibleGross = postPromotionGross;
        }
        long eligibleBase = Math.subtractExact(eligibleGross, vatExempt);
        long nonEligible = Math.subtractExact(postPromotionGross, eligibleGross);
        if (eligibleBase < 0) {
            throw new IllegalStateException("remainder identity: the eligible base is negative");
        }
        return new StatutoryCalculation(gross, merchantDiscount, postPromotionGross, eligibleGross, eligibleBase,
                vatExempt, discount, nonEligible, Math.subtractExact(payable, amountCentavos));
    }

    /**
     * The refund's own components, which are the previous snapshot minus the remainder component by component.
     * Each one is asserted non-negative and no larger than the previous snapshot's same component before anything
     * is written: those are the invariants the frozen classification establishes, so a future regression in the
     * scaling refuses loudly instead of writing a negative number the database rejects later.
     */
    private static RefundComponents components(StatutoryCalculation previous, StatutoryCalculation remainder) {
        if (remainder.vatExemptCentavos()
                != Math.subtractExact(remainder.eligibleGrossCentavos(), remainder.eligibleBaseCentavos())) {
            throw new IllegalStateException("remainder identity: vat_exempt is not eligible_gross - eligible_base");
        }
        if (remainder.eligibleBaseCentavos() < 0) {
            throw new IllegalStateException("remainder identity: the eligible base is negative");
        }
        return new RefundComponents(
                component("payable", previous.payableCentavos(), remainder.payableCentavos()),
                component("gross", previous.grossCentavos(), remainder.grossCentavos()),
                component("merchant_discount", previous.merchantDiscountCentavos(),
                        remainder.merchantDiscountCentavos()),
                component("vat_exempt", previous.vatExemptCentavos(), remainder.vatExemptCentavos()),
                component("discount", previous.discountCentavos(), remainder.discountCentavos()),
                remainder);
    }

    private static long component(String name, long previous, long remainder) {
        if (remainder < 0 || remainder > previous) {
            throw new IllegalStateException("refund component bound: " + name + " is outside the previous snapshot");
        }
        return Math.subtractExact(previous, remainder);
    }

    private static void requireWithin(String name, long delta, long component) {
        if (delta < 0 || delta > component) {
            throw new IllegalStateException("refund share bound: " + name + " is outside the previous snapshot");
        }
    }

    /** The self-check: the remainder of a refund of nothing is the charged snapshot, column by column. */
    private static void verifyChargedReproduction(StatutoryCalculation reproduced, StatutoryCalculation charged) {
        requireReproduced("gross", reproduced.grossCentavos(), charged.grossCentavos());
        requireReproduced("merchant_discount", reproduced.merchantDiscountCentavos(),
                charged.merchantDiscountCentavos());
        requireReproduced("eligible_gross", reproduced.eligibleGrossCentavos(), charged.eligibleGrossCentavos());
        requireReproduced("eligible_base", reproduced.eligibleBaseCentavos(), charged.eligibleBaseCentavos());
        requireReproduced("vat_exempt", reproduced.vatExemptCentavos(), charged.vatExemptCentavos());
        requireReproduced("discount", reproduced.discountCentavos(), charged.discountCentavos());
        requireReproduced("non_eligible", reproduced.nonEligibleCentavos(), charged.nonEligibleCentavos());
        requireReproduced("payable", reproduced.payableCentavos(), charged.payableCentavos());
    }

    private static void requireReproduced(String component, long reproduced, long charged) {
        if (reproduced != charged) {
            throw new IllegalStateException(
                    "charged snapshot reproduction: " + component + " does not reproduce the charged order");
        }
    }

    /** The cumulative refunded quantity of every line, including this refund, keyed by line position. */
    private static Map<Integer, Integer> refundedByPosition(OrderFacts order, Map<UUID, Integer> remaining) {
        Map<Integer, Integer> sold = order.keys().quantityByPosition();
        Map<Integer, Integer> refunded = new LinkedHashMap<>();
        order.keys().orderItemIdByPosition().forEach((position, orderItemId) -> {
            Integer left = remaining.get(orderItemId);
            if (left == null) {
                throw new IllegalArgumentException("A line-mode refund states the units left on every line");
            }
            int quantity = soldQuantity(sold, position);
            if (left < 0 || left > quantity) {
                throw new IllegalArgumentException("A line has between zero and its sold quantity left");
            }
            refunded.put(position, quantity - left);
        });
        return refunded;
    }

    private static Map<Integer, Integer> nothingRefunded(OrderFacts order) {
        Map<Integer, Integer> refunded = new LinkedHashMap<>();
        order.keys().quantityByPosition().keySet().forEach(position -> refunded.put(position, 0));
        return refunded;
    }

    private static int soldQuantity(Map<Integer, Integer> sold, int position) {
        Integer quantity = sold.get(position);
        if (quantity == null || quantity < 1) {
            throw new IllegalStateException("priced line keys: a line position has no sold quantity");
        }
        return quantity;
    }

    private static int refunded(Map<Integer, Integer> refundedByPosition, int position) {
        return refundedByPosition.getOrDefault(position, 0);
    }

    /**
     * The refusal of an order whose stored rows cannot be priced. It is a {@code 409} rather than a {@code 500}
     * because the honest statement is that an operator has to look at the order, not that the calculator is wrong.
     */
    static ApiProblemException calculationUnavailable() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This order's calculation cannot be reproduced, so it cannot be refunded here. "
                        + "Ask an administrator to review it.",
                "refund-calculation-unavailable");
    }
}
