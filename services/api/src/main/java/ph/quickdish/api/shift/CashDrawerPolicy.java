package ph.quickdish.api.shift;

import java.time.LocalTime;

/**
 * The drawer arithmetic, as one pure function over five amounts, and the two constants that decide when a person
 * has to look at the result.
 *
 * <p>Change given to a customer needs no term of its own: a cash tender stores the sale as the payment's amount
 * and the change beside it, and only the sale stays in the drawer.
 */
public final class CashDrawerPolicy {

    /**
     * The variance a close may carry without a manager's approval, applied symmetrically: PHP 20.00, which is a
     * miscounted note's worth. It is a product constant rather than a per-restaurant setting, because its only
     * effect is whether a manager is asked to look, and zero tolerance would make approval a reflex.
     */
    public static final long TOLERANCE_CENTAVOS = 2_000L;

    /**
     * When a business day is taken to start, in Asia/Manila. Before it there is no safe default business date for
     * a Z-read: a read taken at 02:10 usually means the night that just ended, and silently taking today would
     * lock a trading day that has not happened yet.
     */
    public static final LocalTime DAY_START = LocalTime.of(4, 0);

    private CashDrawerPolicy() {
    }

    /**
     * What the drawer should hold: the float, plus the cash taken, less the cash handed back, plus what was paid
     * in, less what was paid out. It is signed, because a day that handed back more cash than it took really can
     * owe the drawer money.
     *
     * @throws ArithmeticException when the terms overflow, which no real drawer reaches and which a bug would
     */
    public static long expected(long openingFloatCentavos, long cashSalesCentavos, long cashRefundedCentavos,
            long paidInCentavos, long paidOutCentavos) {
        long expected = Math.addExact(openingFloatCentavos, cashSalesCentavos);
        expected = Math.subtractExact(expected, cashRefundedCentavos);
        expected = Math.addExact(expected, paidInCentavos);
        return Math.subtractExact(expected, paidOutCentavos);
    }

    /** What was counted less what was expected: positive is over, negative is short, zero is exact. */
    public static long variance(long countedCentavos, long expectedCentavos) {
        return Math.subtractExact(countedCentavos, expectedCentavos);
    }

    /** Whether a variance is small enough that no manager has to approve it. The bound itself is within. */
    public static boolean withinTolerance(long varianceCentavos) {
        return Math.abs(varianceCentavos) <= TOLERANCE_CENTAVOS;
    }
}
