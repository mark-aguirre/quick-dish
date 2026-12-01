package ph.quickdish.api.discount;

/**
 * Exact centavo components persisted in a calculation snapshot, in the order the two layers run: the trusted
 * catalog gross, what merchant promotions took off it, and the statutory Senior Citizen/PWD result of the net
 * amount that remained. The whole order reconciles as
 * {@code payable = gross - merchantDiscount - vatExempt - statutoryDiscount}.
 *
 * @param grossCentavos the trusted catalog gross, before any promotion
 * @param merchantDiscountCentavos what merchant promotions took off the order
 * @param postPromotionGrossCentavos {@code gross - merchantDiscount}; the amount the statutory layer worked from
 * @param eligibleGrossCentavos the post-promotion amount of the statutory-eligible lines
 * @param eligibleBaseCentavos the VAT-exclusive base of those lines
 * @param vatExemptCentavos the VAT removed from them
 * @param discountCentavos the statutory discount on their base
 * @param nonEligibleCentavos the post-promotion amount of every other line
 * @param payableCentavos what the customer owes
 */
public record StatutoryCalculation(
        long grossCentavos,
        long merchantDiscountCentavos,
        long postPromotionGrossCentavos,
        long eligibleGrossCentavos,
        long eligibleBaseCentavos,
        long vatExemptCentavos,
        long discountCentavos,
        long nonEligibleCentavos,
        long payableCentavos) {

    /** A calculation of an order no merchant promotion touched. */
    public StatutoryCalculation(long grossCentavos, long eligibleGrossCentavos, long eligibleBaseCentavos,
            long vatExemptCentavos, long discountCentavos, long nonEligibleCentavos, long payableCentavos) {
        this(grossCentavos, 0, grossCentavos, eligibleGrossCentavos, eligibleBaseCentavos, vatExemptCentavos,
                discountCentavos, nonEligibleCentavos, payableCentavos);
    }

    public StatutoryCalculation {
        if (grossCentavos < 0 || merchantDiscountCentavos < 0 || postPromotionGrossCentavos < 0
                || eligibleGrossCentavos < 0 || eligibleBaseCentavos < 0
                || vatExemptCentavos < 0 || discountCentavos < 0 || nonEligibleCentavos < 0
                || payableCentavos < 0) {
            throw new IllegalArgumentException("Calculation amounts must not be negative");
        }
        if (postPromotionGrossCentavos != grossCentavos - merchantDiscountCentavos) {
            throw new IllegalArgumentException("Post-promotion amount does not reconcile to gross");
        }
        if (nonEligibleCentavos != postPromotionGrossCentavos - eligibleGrossCentavos) {
            throw new IllegalArgumentException("Non-eligible amount does not reconcile to the post-promotion gross");
        }
        if (payableCentavos != postPromotionGrossCentavos - vatExemptCentavos - discountCentavos) {
            throw new IllegalArgumentException("Payable amount does not reconcile to gross");
        }
    }

    /**
     * The same statutory result, read as the second layer over a merchant discount. The amounts this was
     * calculated from are the net ones, so only the gross and the merchant columns move.
     *
     * @throws IllegalStateException when a merchant discount was already applied
     */
    public StatutoryCalculation withMerchantDiscount(long merchantDiscountCentavos) {
        if (this.merchantDiscountCentavos != 0) {
            throw new IllegalStateException("This calculation already carries a merchant discount");
        }
        if (merchantDiscountCentavos == 0) {
            return this;
        }
        return new StatutoryCalculation(Math.addExact(postPromotionGrossCentavos, merchantDiscountCentavos),
                merchantDiscountCentavos, postPromotionGrossCentavos, eligibleGrossCentavos, eligibleBaseCentavos,
                vatExemptCentavos, discountCentavos, nonEligibleCentavos, payableCentavos);
    }
}
