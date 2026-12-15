package ph.quickdish.api.discount;

import java.util.List;
import java.util.Objects;
import ph.quickdish.api.catalog.TaxTreatment;

/**
 * Trusted gross line amounts and classifications supplied to the pure statutory calculator.
 *
 * @param taxProfile the restaurant's tax standing; an absent one is VAT-registered, which is how every order
 *        placed before tax settings existed was priced
 */
public record StatutoryCalculationInput(StatutoryClaimType claimType, List<Line> lines, TaxProfile taxProfile) {

    public StatutoryCalculationInput {
        Objects.requireNonNull(lines, "lines");
        lines = List.copyOf(lines);
        taxProfile = taxProfile == null ? TaxProfile.VAT_REGISTERED : taxProfile;
    }

    /** Compatibility constructor for a VAT-registered restaurant, which is every one of them by default. */
    public StatutoryCalculationInput(StatutoryClaimType claimType, List<Line> lines) {
        this(claimType, lines, TaxProfile.VAT_REGISTERED);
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
