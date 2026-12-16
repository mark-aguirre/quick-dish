package ph.quickdish.api.discount;

/**
 * The dine-in service charge: a pure, versioned function of one rate and one base amount. No I/O, no Spring, no
 * {@code BigDecimal} and no floating point. Every amount is whole centavos in {@code long}, and the one rounding
 * goes through {@link RefundCalculator#allocate(long, long, long)}, which is the half-up allocation the refund
 * arithmetic already uses.
 *
 * <h2>The rules it encodes, and why</h2>
 *
 * <p><strong>The base is the payable amount of food and drink, after promotions and after a Senior Citizen or PWD
 * claim.</strong> A statutory discount applies to the sale of goods and services, and the service charge is not one
 * of the goods sold: it is a charge on the bill. So the claim never reaches the service charge itself — which is
 * what {@link StatutoryDiscountCalculator} already does, because the service charge is not one of its lines — and
 * the service charge is in turn charged on what the diner actually owes for the food and drink. A senior whose food
 * came to PHP 800 after their discount pays the service charge on PHP 800, never on the undiscounted PHP 1,000.
 *
 * <p><strong>It is taxable.</strong> For a VAT-registered restaurant a service charge is part of gross receipts, so
 * the amount this returns is VAT-inclusive exactly as menu prices are, and the receipt reports it under VATable
 * sales and its VAT rather than outside the sale classes. Nothing here divides by the VAT multiplier: the receipt
 * does that once, on the whole VATable amount, which is what keeps
 * {@code vatableSales + vatAmount = vatableGross} exact to the centavo.
 *
 * <p><strong>Every order charges it.</strong> QuickDish is table ordering: an order exists only against a table and
 * a chair, so every order it can price is a dine-in order and there is no channel to discriminate on. A restaurant
 * that does not want the charge sets the rate to zero, which is where every restaurant starts.
 */
public final class ServiceCharge {

    /** The highest rate an administrator may set: 20 percent, far above the 10 percent that is customary. */
    public static final int MAX_RATE_BASIS_POINTS = 2000;

    /** The denominator of a basis-point rate. 10,000 basis points is 100 percent. */
    private static final int BASIS_POINTS = 10_000;

    private ServiceCharge() {
    }

    /**
     * The service charge on one payable amount, rounded half up to the centavo.
     *
     * @param payableCentavos what the diner owes for food and drink, after promotions and any statutory discount
     * @param rateBasisPoints the rate the order snapshotted; zero returns zero without dividing
     * @throws IllegalArgumentException when either argument is outside its range
     */
    public static long on(long payableCentavos, int rateBasisPoints) {
        if (payableCentavos < 0) {
            throw new IllegalArgumentException("A payable amount is never negative");
        }
        requireRate(rateBasisPoints);
        if (rateBasisPoints == 0 || payableCentavos == 0) {
            return 0;
        }
        return RefundCalculator.allocate(payableCentavos, rateBasisPoints, BASIS_POINTS);
    }

    /**
     * The rate as stored, with a null read as "charges none". A settings document that omits the field switches the
     * charge off, which is what a whole-document replace means.
     *
     * @throws IllegalArgumentException when the rate is negative or above {@link #MAX_RATE_BASIS_POINTS}
     */
    public static int requireRate(Integer rateBasisPoints) {
        if (rateBasisPoints == null) {
            return 0;
        }
        if (rateBasisPoints < 0 || rateBasisPoints > MAX_RATE_BASIS_POINTS) {
            throw new IllegalArgumentException(
                    "Enter a service charge between 0 and 20 percent, with at most two decimal places.");
        }
        return rateBasisPoints;
    }

    /**
     * How much of a remaining service charge goes back with a refund that takes back {@code refundedCentavos} of a
     * remaining {@code remainingCentavos}. One cumulative half-up allocation, which is how
     * {@link RefundCalculator} prorates the merchant discount, the VAT it exempted and the statutory discount: the
     * shares of successive refunds telescope, so they can never add up to more than was charged, and the refund
     * that takes the last of the base returns exactly the last of the charge.
     *
     * @param serviceChargeRemainingCentavos what is left of the order's service charge
     * @param refundedCentavos what this refund takes back of the base
     * @param remainingCentavos what was left of the base before this refund
     * @throws IllegalArgumentException when a share is asked for of more base than remains
     */
    public static long share(long serviceChargeRemainingCentavos, long refundedCentavos, long remainingCentavos) {
        if (serviceChargeRemainingCentavos < 0 || refundedCentavos < 0 || remainingCentavos < 0) {
            throw new IllegalArgumentException("A refund share is made of amounts that are never negative");
        }
        if (refundedCentavos > remainingCentavos) {
            throw new IllegalArgumentException("A refund cannot take back more than remains");
        }
        if (serviceChargeRemainingCentavos == 0) {
            return 0;
        }
        if (remainingCentavos == 0 || refundedCentavos == remainingCentavos) {
            // Nothing of the base is left to prorate against, or this refund takes all of it: either way the whole
            // remaining charge goes back, which is the case a division would only approximate.
            return serviceChargeRemainingCentavos;
        }
        return RefundCalculator.allocate(serviceChargeRemainingCentavos, refundedCentavos, remainingCentavos);
    }
}
