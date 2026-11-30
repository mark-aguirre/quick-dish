package ph.quickdish.api.discount;

/** Exact centavo components persisted in a calculation snapshot. */
public record StatutoryCalculation(
        long grossCentavos,
        long eligibleGrossCentavos,
        long eligibleBaseCentavos,
        long vatExemptCentavos,
        long discountCentavos,
        long nonEligibleCentavos,
        long payableCentavos) {

    public StatutoryCalculation {
        if (grossCentavos < 0 || eligibleGrossCentavos < 0 || eligibleBaseCentavos < 0
                || vatExemptCentavos < 0 || discountCentavos < 0 || nonEligibleCentavos < 0
                || payableCentavos < 0) {
            throw new IllegalArgumentException("Calculation amounts must not be negative");
        }
        if (nonEligibleCentavos != grossCentavos - eligibleGrossCentavos) {
            throw new IllegalArgumentException("Non-eligible amount does not reconcile to gross");
        }
        if (payableCentavos != grossCentavos - vatExemptCentavos - discountCentavos) {
            throw new IllegalArgumentException("Payable amount does not reconcile to gross");
        }
    }
}
