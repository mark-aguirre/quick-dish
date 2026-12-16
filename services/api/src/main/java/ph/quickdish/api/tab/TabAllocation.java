package ph.quickdish.api.tab;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import ph.quickdish.api.discount.RefundCalculator;

/**
 * How one amount is divided between the shares of a tab: a <em>cumulative</em> allocation, never a per-share
 * division. Share <em>k</em> of amount <em>A</em> over weights {@code w_1..w_N} gets
 * {@code allocate(A, W_k, W_total) - allocate(A, W_(k-1), W_total)}, where {@code W_k} is the cumulative weight up
 * to and including that share and {@link RefundCalculator#allocate(long, long, long)} is the half-up primitive the
 * refund arithmetic already uses.
 *
 * <p>The differences telescope, so the parts sum to <em>A</em> exactly for any N and any weights, with at most one
 * centavo between two otherwise equal parts and none at all against the total. That is the whole reason this is a
 * cumulative allocation rather than {@code A / N} with the remainder on the last share: the division is equal to
 * this one for an even split and wrong for a weighted one, and it needs its own remainder bookkeeping.
 *
 * <p>It is pure: no I/O, no Spring, no {@code BigDecimal} and no floating point. Every amount is whole centavos in
 * {@code long}.
 */
public final class TabAllocation {

    private TabAllocation() {
    }

    /**
     * The even division of {@code amountCentavos} between {@code shareCount} shares. It is the weighted allocation
     * with every weight one, stated separately because it is the common case and because it needs no weight list.
     *
     * @throws IllegalArgumentException when the amount is negative or the count is not positive
     */
    public static List<Long> even(long amountCentavos, int shareCount) {
        if (shareCount < 1) {
            throw new IllegalArgumentException("A split has at least one share");
        }
        long[] weights = new long[shareCount];
        java.util.Arrays.fill(weights, 1L);
        return weighted(amountCentavos, weights);
    }

    /**
     * The division of {@code amountCentavos} in proportion to {@code weights}. Every part is non-negative and the
     * parts sum to the amount exactly. Weights that are all zero divide the amount evenly instead of refusing: an
     * allocation of a service charge over shares that are all free has no proportion to follow, and giving each
     * share nothing would lose the charge.
     *
     * @throws IllegalArgumentException when the amount or any weight is negative, or there are no weights
     */
    public static List<Long> weighted(long amountCentavos, long... weights) {
        Objects.requireNonNull(weights, "weights");
        if (amountCentavos < 0) {
            throw new IllegalArgumentException("An allocated amount is never negative");
        }
        if (weights.length == 0) {
            throw new IllegalArgumentException("An allocation needs at least one share");
        }
        long total = 0;
        for (long weight : weights) {
            if (weight < 0) {
                throw new IllegalArgumentException("An allocation weight is never negative");
            }
            total = Math.addExact(total, weight);
        }
        if (total == 0) {
            return even(amountCentavos, weights.length);
        }
        List<Long> parts = new ArrayList<>(weights.length);
        long cumulative = 0;
        long allocated = 0;
        for (long weight : weights) {
            cumulative = Math.addExact(cumulative, weight);
            long upToHere = RefundCalculator.allocate(amountCentavos, cumulative, total);
            parts.add(Math.subtractExact(upToHere, allocated));
            allocated = upToHere;
        }
        return List.copyOf(parts);
    }

    /**
     * One share's portion of one line on an even split: the difference of two cumulative allocations over the
     * share index, which is what gives every share a 1/N portion of every line with that line's tax treatment and
     * eligibility preserved.
     *
     * @param shareIndex the share's place in the plan, counted from zero
     * @throws IllegalArgumentException when the index is outside the plan
     */
    public static long portion(long amountCentavos, int shareIndex, int shareCount) {
        if (shareIndex < 0 || shareIndex >= shareCount) {
            throw new IllegalArgumentException("A share index is inside its own plan");
        }
        return even(amountCentavos, shareCount).get(shareIndex);
    }
}
