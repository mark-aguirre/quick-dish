package ph.quickdish.api.discount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.discount.StatutoryCalculationInput.Line;

class StatutoryDiscountCalculatorTest {

    private final StatutoryDiscountCalculator calculator = new StatutoryDiscountCalculator();

    @Test
    void regularOrderKeepsTheGrossAmount() {
        StatutoryCalculation result = calculate(null, line(112_000, TaxTreatment.VATABLE, true));

        assertThat(result).isEqualTo(new StatutoryCalculation(
                112_000, 0, 0, 0, 0, 112_000, 112_000));
    }

    @Test
    void seniorReceivesVatExemptionAndTwentyPercentFromVatExclusiveBase() {
        StatutoryCalculation result = calculate(StatutoryClaimType.SENIOR_CITIZEN,
                line(112_000, TaxTreatment.VATABLE, true));

        assertThat(result.grossCentavos()).isEqualTo(112_000);
        assertThat(result.eligibleGrossCentavos()).isEqualTo(112_000);
        assertThat(result.eligibleBaseCentavos()).isEqualTo(100_000);
        assertThat(result.vatExemptCentavos()).isEqualTo(12_000);
        assertThat(result.discountCentavos()).isEqualTo(20_000);
        assertThat(result.nonEligibleCentavos()).isZero();
        assertThat(result.payableCentavos()).isEqualTo(80_000);
    }

    @Test
    void pwdUsesTheSameStatutoryCalculation() {
        assertThat(calculate(StatutoryClaimType.PWD, line(112_000, TaxTreatment.VATABLE, true)))
                .isEqualTo(calculate(StatutoryClaimType.SENIOR_CITIZEN,
                        line(112_000, TaxTreatment.VATABLE, true)));
    }

    @Test
    void onlyEligibleLinesReceiveTheBenefit() {
        StatutoryCalculation result = calculate(StatutoryClaimType.SENIOR_CITIZEN,
                line(112_000, TaxTreatment.VATABLE, true),
                line(50_000, TaxTreatment.VATABLE, false));

        assertThat(result.grossCentavos()).isEqualTo(162_000);
        assertThat(result.eligibleGrossCentavos()).isEqualTo(112_000);
        assertThat(result.nonEligibleCentavos()).isEqualTo(50_000);
        assertThat(result.payableCentavos()).isEqualTo(130_000);
    }

    @Test
    void alreadyExemptAndZeroRatedLinesGetDiscountWithoutSecondVatExemption() {
        StatutoryCalculation result = calculate(StatutoryClaimType.PWD,
                line(50_000, TaxTreatment.VAT_EXEMPT, true),
                line(25_000, TaxTreatment.ZERO_RATED, true));

        assertThat(result.eligibleBaseCentavos()).isEqualTo(75_000);
        assertThat(result.vatExemptCentavos()).isZero();
        assertThat(result.discountCentavos()).isEqualTo(15_000);
        assertThat(result.payableCentavos()).isEqualTo(60_000);
    }

    @Test
    void grossLineAmountIncludesProductAndModifierPricingBeforeCalculation() {
        StatutoryCalculation result = calculate(StatutoryClaimType.SENIOR_CITIZEN,
                line(44_800, TaxTreatment.VATABLE, true));

        assertThat(result.eligibleBaseCentavos()).isEqualTo(40_000);
        assertThat(result.vatExemptCentavos()).isEqualTo(4_800);
        assertThat(result.discountCentavos()).isEqualTo(8_000);
        assertThat(result.payableCentavos()).isEqualTo(32_000);
    }

    @Test
    void zeroPricedLinesRemainExact() {
        StatutoryCalculation result = calculate(StatutoryClaimType.PWD,
                line(0, TaxTreatment.VATABLE, true));

        assertThat(result).isEqualTo(new StatutoryCalculation(0, 0, 0, 0, 0, 0, 0));
    }

    @Test
    void aggregatesUnroundedVatBasesBeforeHalfUpRounding() {
        StatutoryCalculation result = calculate(StatutoryClaimType.SENIOR_CITIZEN,
                line(1, TaxTreatment.VATABLE, true),
                line(1, TaxTreatment.VATABLE, true),
                line(1, TaxTreatment.VATABLE, true));

        assertThat(result.eligibleBaseCentavos()).isEqualTo(3);
        assertThat(result.vatExemptCentavos()).isZero();
        assertThat(result.discountCentavos()).isEqualTo(1);
        assertThat(result.payableCentavos()).isEqualTo(2);
    }

    @Test
    void everyResultSatisfiesTheSnapshotIdentity() {
        StatutoryCalculation result = calculate(StatutoryClaimType.PWD,
                line(12_345, TaxTreatment.VATABLE, true),
                line(6_789, TaxTreatment.VAT_EXEMPT, true),
                line(4_321, TaxTreatment.VATABLE, false));

        assertThat(result.payableCentavos()).isEqualTo(result.grossCentavos()
                - result.vatExemptCentavos() - result.discountCentavos());
        assertThat(result.nonEligibleCentavos())
                .isEqualTo(result.grossCentavos() - result.eligibleGrossCentavos());
    }

    // ------------------------------------------------------------------------- a non-VAT restaurant (D5)

    @Test
    void aNonVatRestaurantRemovesNoVatAndDiscountsTheSellingPrice() {
        StatutoryCalculation result = calculate(StatutoryClaimType.SENIOR_CITIZEN, TaxProfile.NON_VAT,
                line(112_000, TaxTreatment.VATABLE, true));

        // Its prices contain no VAT, so there is nothing to strip: the base is the gross itself.
        assertThat(result.eligibleGrossCentavos()).isEqualTo(112_000);
        assertThat(result.eligibleBaseCentavos()).isEqualTo(112_000);
        assertThat(result.vatExemptCentavos()).isZero();
        assertThat(result.discountCentavos()).isEqualTo(22_400);
        assertThat(result.payableCentavos()).isEqualTo(89_600);
    }

    @Test
    void aNonVatRestaurantTreatsEveryTaxClassTheSameWay() {
        StatutoryCalculation result = calculate(StatutoryClaimType.PWD, TaxProfile.NON_VAT,
                line(50_000, TaxTreatment.VATABLE, true),
                line(30_000, TaxTreatment.VAT_EXEMPT, true),
                line(20_000, TaxTreatment.ZERO_RATED, false));

        assertThat(result.eligibleBaseCentavos()).isEqualTo(80_000);
        assertThat(result.vatExemptCentavos()).isZero();
        assertThat(result.discountCentavos()).isEqualTo(16_000);
        assertThat(result.nonEligibleCentavos()).isEqualTo(20_000);
        assertThat(result.payableCentavos()).isEqualTo(84_000);
    }

    @Test
    void anAbsentProfileIsVatRegistered() {
        assertThat(calculate(StatutoryClaimType.SENIOR_CITIZEN, (TaxProfile) null,
                line(112_000, TaxTreatment.VATABLE, true)))
                .isEqualTo(calculate(StatutoryClaimType.SENIOR_CITIZEN, TaxProfile.VAT_REGISTERED,
                        line(112_000, TaxTreatment.VATABLE, true)))
                .isEqualTo(calculate(StatutoryClaimType.SENIOR_CITIZEN, line(112_000, TaxTreatment.VATABLE, true)));
    }

    @Test
    void rejectsNegativeLinesAndOverflowingOrders() {
        assertThatThrownBy(() -> line(-1, TaxTreatment.VATABLE, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> calculate(StatutoryClaimType.PWD,
                line(Long.MAX_VALUE, TaxTreatment.VATABLE, false),
                line(1, TaxTreatment.VATABLE, false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too large");
    }

    private StatutoryCalculation calculate(StatutoryClaimType type, Line... lines) {
        return calculator.calculate(new StatutoryCalculationInput(type, List.of(lines)));
    }

    private StatutoryCalculation calculate(StatutoryClaimType type, TaxProfile profile, Line... lines) {
        return calculator.calculate(new StatutoryCalculationInput(type, List.of(lines), profile));
    }

    private static Line line(long grossCentavos, TaxTreatment treatment, boolean eligible) {
        return new Line(grossCentavos, treatment, eligible);
    }
}
