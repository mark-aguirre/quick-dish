package ph.quickdish.api.tab;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import ph.quickdish.api.discount.ServiceCharge;

/**
 * The arithmetic of one settled tab, as a pure function of the shares' payable amounts and the rate the tab
 * snapshotted when it opened. No I/O, no Spring, no {@code BigDecimal} and no floating point.
 *
 * <p>The service charge is computed <strong>once</strong> on the tab's post-discount total and then allocated
 * across the shares pro rata by payable ({@link TabAllocation}), which is the only ordering that gives both of the
 * things the bill needs: one rounding at the tab level, and
 * {@code Σ share.serviceCharge = ServiceCharge.on(Σ share.payable, rate)} by construction. Computing the charge per
 * share instead would round N times and could differ from the tab's own figure by up to N-1 centavos, which is a
 * receipt an owner cannot reconcile.
 *
 * <p>Each share's amount due is its payable plus its part of that charge, so
 * {@code Σ share.amountDue = tab.amountDue} exactly, which the database asserts again with a deferred constraint
 * trigger.
 */
public final class TabMoney {

    private TabMoney() {
    }

    /**
     * The priced shares of one plan.
     *
     * @param shares every share in plan order, each with its payable, its charge and its amount due
     * @param serviceChargeCentavos the tab's whole service charge, which the shares' parts sum to exactly
     * @param amountDueCentavos the plan's frozen total, which the shares' amounts sum to exactly
     */
    public record Priced(List<Share> shares, long serviceChargeCentavos, long amountDueCentavos) {

        public Priced {
            shares = List.copyOf(shares);
        }
    }

    /**
     * One share's money.
     *
     * @param payableCentavos the food and drink this share pays for, after whichever discount it was given
     * @param serviceChargeCentavos this share's part of the tab's charge, allocated pro rata by payable
     * @param amountDueCentavos the two above added, which is what the hosted checkout charges
     */
    public record Share(long payableCentavos, long serviceChargeCentavos, long amountDueCentavos) {

        public Share {
            if (amountDueCentavos != Math.addExact(payableCentavos, serviceChargeCentavos)) {
                throw new IllegalStateException("A share's amount is its payable plus its service charge");
            }
        }
    }

    /**
     * Prices the shares of one plan from their payable amounts.
     *
     * @param payableCentavos every share's payable, in plan order; at least one
     * @param serviceChargeRateBasisPoints the rate the tab snapshotted when it opened
     * @throws IllegalArgumentException when there are no shares, or a payable is negative
     */
    public static Priced price(List<Long> payableCentavos, int serviceChargeRateBasisPoints) {
        Objects.requireNonNull(payableCentavos, "payableCentavos");
        if (payableCentavos.isEmpty()) {
            throw new IllegalArgumentException("A split plan has at least one share");
        }
        long[] weights = new long[payableCentavos.size()];
        long payable = 0;
        for (int index = 0; index < payableCentavos.size(); index++) {
            long sharePayable = payableCentavos.get(index);
            if (sharePayable < 0) {
                throw new IllegalArgumentException("A share's payable is never negative");
            }
            weights[index] = sharePayable;
            payable = Math.addExact(payable, sharePayable);
        }
        long charge = ServiceCharge.on(payable, serviceChargeRateBasisPoints);
        List<Long> parts = TabAllocation.weighted(charge, weights);

        List<Share> shares = new ArrayList<>(payableCentavos.size());
        long amountDue = 0;
        for (int index = 0; index < payableCentavos.size(); index++) {
            long sharePayable = payableCentavos.get(index);
            long sharePart = parts.get(index);
            long shareDue = Math.addExact(sharePayable, sharePart);
            shares.add(new Share(sharePayable, sharePart, shareDue));
            amountDue = Math.addExact(amountDue, shareDue);
        }
        if (amountDue != Math.addExact(payable, charge)) {
            throw new IllegalStateException("The shares do not sum to the tab's amount due");
        }
        return new Priced(shares, charge, amountDue);
    }

    /**
     * The running total of an open tab: the net of its live rounds plus the service charge on that net. It is the
     * figure the diner's page shows while food is still arriving, and it is frozen the moment a plan is created.
     */
    public static long runningAmountDue(long roundNetCentavos, int serviceChargeRateBasisPoints) {
        if (roundNetCentavos < 0) {
            throw new IllegalArgumentException("A tab's running total is never negative");
        }
        return Math.addExact(roundNetCentavos,
                ServiceCharge.on(roundNetCentavos, serviceChargeRateBasisPoints));
    }
}
