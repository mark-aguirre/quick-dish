package ph.quickdish.api.discount;

import java.util.List;
import java.util.Objects;
import ph.quickdish.api.catalog.TaxTreatment;

/** Trusted gross line amounts and classifications supplied to the pure statutory calculator. */
public record StatutoryCalculationInput(StatutoryClaimType claimType, List<Line> lines) {

    public StatutoryCalculationInput {
        Objects.requireNonNull(lines, "lines");
        lines = List.copyOf(lines);
    }

    /** One priced line including all selected modifier amounts. */
    public record Line(long grossCentavos, TaxTreatment taxTreatment, boolean statutoryDiscountEligible) {
        public Line {
            if (grossCentavos < 0) {
                throw new IllegalArgumentException("grossCentavos must not be negative");
            }
            Objects.requireNonNull(taxTreatment, "taxTreatment");
        }
    }
}
