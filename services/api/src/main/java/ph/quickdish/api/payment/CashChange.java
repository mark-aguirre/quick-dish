package ph.quickdish.api.payment;

/**
 * The whole of the cash arithmetic: change is the tender less the amount due, in exact centavos.
 *
 * <p>There is no rounding. A rounding rule would change the VAT base and the receipt's amount block, which needs
 * accounting sign-off, and nothing asks for five- or twenty-five-centavo rounding; a tender is an exact number of
 * centavos and so is the change.
 *
 * <p>Two bounds, and only two. The tender must cover the amount due, because a part payment is not a payment:
 * one subject, one payment, one tender. And it may exceed the amount due by at most {@link #MAX_CHANGE_CENTAVOS},
 * which catches an extra zero typed into the tender without ever refusing a plausible banknote.
 */
final class CashChange {

    /** PHP 10,000, the most change one sale can give back. */
    static final long MAX_CHANGE_CENTAVOS = 1_000_000L;

    private CashChange() {
    }

    /**
     * @param amountDueCentavos what the customer owes, which is always positive by the time this is asked
     * @param tenderedCentavos what the customer handed over
     * @return the change to give back, which is zero for an exact tender — a cash sale with no change, not a
     *         missing figure
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400 cash-tender-invalid} when the tender does
     *         not cover the amount due or exceeds it by more than the change cap. The detail names the bound that
     *         was crossed and never the drawer's contents
     */
    static long of(long amountDueCentavos, long tenderedCentavos) {
        if (amountDueCentavos <= 0) {
            throw new IllegalArgumentException("A cash tender settles a positive amount");
        }
        if (tenderedCentavos < amountDueCentavos) {
            throw CashRules.tenderInvalid("The tender does not cover the PHP %s due."
                    .formatted(Money.pesos(amountDueCentavos)));
        }
        long change = Math.subtractExact(tenderedCentavos, amountDueCentavos);
        if (change > MAX_CHANGE_CENTAVOS) {
            throw CashRules.tenderInvalid("A tender may be at most PHP %s above the amount due."
                    .formatted(Money.pesos(MAX_CHANGE_CENTAVOS)));
        }
        return change;
    }
}
