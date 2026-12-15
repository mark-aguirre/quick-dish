package ph.quickdish.api.discount;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.discount.StatutoryCalculationInput.Line;

/** Pure, versioned Senior Citizen/PWD VAT-exemption and discount calculation. */
public final class StatutoryDiscountCalculator {

    private static final int INTERMEDIATE_SCALE = 6;

    public StatutoryCalculation calculate(StatutoryCalculationInput input) {
        Objects.requireNonNull(input, "input");
        try {
            long gross = totalGross(input);
            if (input.claimType() == null) {
                return new StatutoryCalculation(gross, 0, 0, 0, 0, gross, gross);
            }

            long eligibleGross = 0;
            long eligibleVatableGross = 0;
            long eligibleNotVatableGross = 0;
            BigDecimal exactVatableBase = BigDecimal.ZERO;
            // A non-VAT restaurant's prices contain no VAT, so no line is VATable here however the catalog
            // classifies it: nothing is removed and the statutory discount applies to the selling price itself.
            boolean vatRegistered = input.taxProfile().vatRegistered();
            for (Line line : input.lines()) {
                if (!line.statutoryDiscountEligible()) {
                    continue;
                }
                eligibleGross = Math.addExact(eligibleGross, line.grossCentavos());
                if (vatRegistered && line.taxTreatment() == TaxTreatment.VATABLE) {
                    eligibleVatableGross = Math.addExact(eligibleVatableGross, line.grossCentavos());
                    exactVatableBase = exactVatableBase.add(BigDecimal.valueOf(line.grossCentavos())
                            .divide(StatutoryPolicy.VAT_MULTIPLIER, INTERMEDIATE_SCALE, RoundingMode.HALF_UP));
                } else {
                    eligibleNotVatableGross = Math.addExact(eligibleNotVatableGross, line.grossCentavos());
                }
            }

            long vatableBase = exactVatableBase.setScale(0, RoundingMode.HALF_UP).longValueExact();
            long eligibleBase = Math.addExact(vatableBase, eligibleNotVatableGross);
            long vatExempt = Math.subtractExact(eligibleVatableGross, vatableBase);
            long discount = BigDecimal.valueOf(eligibleBase).multiply(StatutoryPolicy.DISCOUNT_RATE)
                    .setScale(0, RoundingMode.HALF_UP).longValueExact();
            long nonEligible = Math.subtractExact(gross, eligibleGross);
            long payable = Math.subtractExact(Math.subtractExact(gross, vatExempt), discount);
            return new StatutoryCalculation(gross, eligibleGross, eligibleBase, vatExempt, discount,
                    nonEligible, payable);
        } catch (ArithmeticException tooLarge) {
            throw new IllegalArgumentException("The order amount is too large", tooLarge);
        }
    }

    private static long totalGross(StatutoryCalculationInput input) {
        long total = 0;
        for (Line line : input.lines()) {
            total = Math.addExact(total, line.grossCentavos());
        }
        return total;
    }
}
