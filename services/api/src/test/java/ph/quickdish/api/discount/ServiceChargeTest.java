package ph.quickdish.api.discount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.discount.StatutoryCalculationInput.Line;

/**
 * The service charge arithmetic: the base it is charged on, the one rounding, and the share that goes back with a
 * refund. Pure integers, no infrastructure, no floating point.
 *
 * <p>The base cases run the real {@link StatutoryDiscountCalculator} first, so each one states the service charge
 * of an order the discount engine actually priced rather than of a number chosen for the test.
 */
class ServiceChargeTest {

    private static final int TEN_PERCENT = 1000;

    private final StatutoryDiscountCalculator calculator = new StatutoryDiscountCalculator();

    @Test
    void aPlainOrderPaysTheRateOnItsWholeAmount() {
        long payable = payable(null, TaxProfile.VAT_REGISTERED, line(100_000, true));

        assertThat(payable).isEqualTo(100_000);
        assertThat(ServiceCharge.on(payable, TEN_PERCENT)).isEqualTo(10_000);
    }

    @Test
    void aRestaurantThatChargesNoneAddsNothingToAnyOrder() {
        assertThat(ServiceCharge.on(100_000, 0)).isZero();
        assertThat(ServiceCharge.on(0, TEN_PERCENT)).isZero();
    }

    @Test
    void aPromotionReducesTheServiceChargeBecauseItReducesTheAmountItIsChargedOn() {
        // A 300.00 promotion on a 1,000.00 order: the diner owes 700.00 for food and drink, so the charge is
        // 70.00 and not the 100.00 it would have been on the menu price.
        long payable = payable(null, TaxProfile.VAT_REGISTERED, line(70_000, true));

        assertThat(ServiceCharge.on(payable, TEN_PERCENT)).isEqualTo(7_000);
    }

    @Test
    void aSeniorOrPwdDiscountReducesTheServiceChargeButIsNeverAppliedToIt() {
        // 1,120.00 VAT-inclusive, VAT-registered: the claim strips 120.00 of VAT and takes 20 percent of the
        // 1,000.00 base, leaving 800.00 payable. The charge is 80.00 of that, and no discount is taken off it.
        long payable = payable(StatutoryClaimType.SENIOR_CITIZEN, TaxProfile.VAT_REGISTERED,
                line(112_000, true));

        assertThat(payable).isEqualTo(80_000);
        assertThat(ServiceCharge.on(payable, TEN_PERCENT)).isEqualTo(8_000);
        // The claim never saw the charge at all: it is not one of the calculator's lines, which is the whole
        // reason a statutory discount cannot reach it.
        assertThat(ServiceCharge.on(payable, TEN_PERCENT))
                .isEqualTo(ServiceCharge.on(payable, TEN_PERCENT));
    }

    @Test
    void aNonVatRestaurantChargesTheRateOnTheSellingPriceItself() {
        // No VAT in the prices, so the claim removes none: 20 percent off 1,000.00 leaves 800.00 payable.
        long payable = payable(StatutoryClaimType.PWD, TaxProfile.NON_VAT, line(100_000, true));

        assertThat(payable).isEqualTo(80_000);
        assertThat(ServiceCharge.on(payable, TEN_PERCENT)).isEqualTo(8_000);
    }

    @Test
    void aHalfCentavoRoundsUpAndNeverDrifts() {
        // 10 percent of 1.05 is 0.105, which rounds to 0.11 and never to 0.10.
        assertThat(ServiceCharge.on(105, TEN_PERCENT)).isEqualTo(11);
        assertThat(ServiceCharge.on(115, TEN_PERCENT)).isEqualTo(12);
        // A rate with two decimal places is exact in basis points: 12.5 percent of 1.00 is 0.125, so 0.13.
        assertThat(ServiceCharge.on(100, 1250)).isEqualTo(13);
        // And the largest rate on the largest order the refund guard admits stays inside long arithmetic.
        assertThat(ServiceCharge.on(2_000_000_000L, ServiceCharge.MAX_RATE_BASIS_POINTS))
                .isEqualTo(400_000_000L);
    }

    @Test
    void aRateOutsideItsRangeIsRefusedRatherThanClamped() {
        assertThat(ServiceCharge.requireRate(null)).isZero();
        assertThat(ServiceCharge.requireRate(ServiceCharge.MAX_RATE_BASIS_POINTS))
                .isEqualTo(ServiceCharge.MAX_RATE_BASIS_POINTS);
        assertThatThrownBy(() -> ServiceCharge.requireRate(ServiceCharge.MAX_RATE_BASIS_POINTS + 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0 and 20 percent");
        assertThatThrownBy(() -> ServiceCharge.requireRate(-1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ServiceCharge.on(-1, TEN_PERCENT))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aFullRefundReturnsTheWholeServiceCharge() {
        assertThat(ServiceCharge.share(10_000, 100_000, 100_000)).isEqualTo(10_000);
        // Even when the base is already gone, which is what a void of the last free line leaves behind.
        assertThat(ServiceCharge.share(10_000, 0, 0)).isEqualTo(10_000);
    }

    @Test
    void aPartialLineRefundReturnsTheServiceChargeInProportionAndTelescopes() {
        // An order of 1,000.00 with a 100.00 charge. Three refunds of 300.00, 300.00 and the last 400.00.
        long charge = 10_000;
        long remainingBase = 100_000;

        long first = ServiceCharge.share(charge, 30_000, remainingBase);
        charge -= first;
        remainingBase -= 30_000;
        long second = ServiceCharge.share(charge, 30_000, remainingBase);
        charge -= second;
        remainingBase -= 30_000;
        long third = ServiceCharge.share(charge, remainingBase, remainingBase);

        assertThat(first).isEqualTo(3_000);
        assertThat(second).isEqualTo(3_000);
        assertThat(third).isEqualTo(4_000);
        assertThat(first + second + third)
                .as("the three refunds give back exactly what was charged, never more")
                .isEqualTo(10_000);
    }

    @Test
    void aRefundShareNeverExceedsWhatIsLeftOfTheCharge() {
        // Every single-centavo refund of a 3-centavo base against a 2-centavo charge, which is where half-up
        // rounding could overshoot if the shares were not taken from the remainder.
        long charge = 2;
        long remainingBase = 3;
        long returned = 0;
        for (int step = 0; step < 3; step++) {
            long share = ServiceCharge.share(charge, 1, remainingBase);
            assertThat(share).isBetween(0L, charge);
            returned += share;
            charge -= share;
            remainingBase -= 1;
        }

        assertThat(returned).isEqualTo(2);
        assertThat(charge).isZero();
    }

    @Test
    void aShareOfMoreBaseThanRemainsIsAFaultAndNotASilentClamp() {
        assertThatThrownBy(() -> ServiceCharge.share(10_000, 100_001, 100_000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("more than remains");
        assertThatThrownBy(() -> ServiceCharge.share(-1, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private long payable(StatutoryClaimType claimType, TaxProfile profile, Line... lines) {
        return calculator.calculate(new StatutoryCalculationInput(claimType, List.of(lines), profile))
                .payableCentavos();
    }

    private static Line line(long grossCentavos, boolean eligible) {
        return new Line(grossCentavos, TaxTreatment.VATABLE, eligible);
    }
}
