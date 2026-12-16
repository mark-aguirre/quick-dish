package ph.quickdish.api.receipt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.receipt.ReceiptAmounts.Line;
import ph.quickdish.api.receipt.ReceiptAmounts.Refund;
import ph.quickdish.api.receipt.ReceiptAmounts.Snapshot;
import ph.quickdish.api.tenant.VatRegistration;

/**
 * The VAT arithmetic of a receipt: the class decomposition, the one rounding, the identity every block satisfies,
 * and the two ways a credit note's classes are derived. Pure integers and no infrastructure.
 */
class ReceiptAmountsTest {

    @Test
    void aPlainVatableSaleReportsItsNetAndItsVatSeparately() {
        ReceiptAmounts amounts = ReceiptAmounts.of(snapshot(112_000, 0, 0, 0, 0, 0, 112_000),
                List.of(line(112_000, TaxTreatment.VATABLE, false)));

        assertThat(amounts.vatableSalesCentavos()).isEqualTo(100_000);
        assertThat(amounts.vatAmountCentavos()).isEqualTo(12_000);
        assertThat(amounts.vatExemptSalesCentavos()).isZero();
        assertThat(amounts.zeroRatedSalesCentavos()).isZero();
        assertThat(amounts.nonVatSalesCentavos()).isZero();
        assertThat(amounts.totalDueCentavos()).isEqualTo(112_000);
    }

    @Test
    void mixedTaxClassesEachReportUnderTheirOwnHeading() {
        ReceiptAmounts amounts = ReceiptAmounts.of(snapshot(162_000, 0, 0, 0, 0, 0, 162_000), List.of(
                line(112_000, TaxTreatment.VATABLE, false),
                line(30_000, TaxTreatment.VAT_EXEMPT, false),
                line(20_000, TaxTreatment.ZERO_RATED, false)));

        assertThat(amounts.vatableSalesCentavos()).isEqualTo(100_000);
        assertThat(amounts.vatAmountCentavos()).isEqualTo(12_000);
        assertThat(amounts.vatExemptSalesCentavos()).isEqualTo(30_000);
        assertThat(amounts.zeroRatedSalesCentavos()).isEqualTo(20_000);
    }

    @Test
    void aStatutoryClaimMovesTheClaimedVatableAmountToVatExemptSales() {
        // One eligible VATable line of P1,120.00: the claim removed P120.00 of VAT and discounted the P1,000.00.
        ReceiptAmounts amounts = ReceiptAmounts.of(
                snapshot(112_000, 0, 112_000, 100_000, 12_000, 20_000, 80_000),
                List.of(line(112_000, TaxTreatment.VATABLE, true)));

        assertThat(amounts.vatableSalesCentavos()).isZero();
        assertThat(amounts.vatAmountCentavos()).isZero();
        assertThat(amounts.vatExemptSalesCentavos()).isEqualTo(100_000);
        assertThat(amounts.statutoryDiscountCentavos()).isEqualTo(20_000);
        assertThat(amounts.totalDueCentavos()).isEqualTo(80_000);
    }

    @Test
    void anEligibleZeroRatedLineIsReportedUnderZeroRatedSalesAndNotUnderVatExempt() {
        // M1: the claimed base keeps each line's own BIR class instead of collapsing into one.
        ReceiptAmounts amounts = ReceiptAmounts.of(
                snapshot(132_000, 0, 132_000, 120_000, 12_000, 24_000, 96_000), List.of(
                        line(112_000, TaxTreatment.VATABLE, true),
                        line(20_000, TaxTreatment.ZERO_RATED, true)));

        assertThat(amounts.zeroRatedSalesCentavos()).isEqualTo(20_000);
        assertThat(amounts.vatExemptSalesCentavos()).isEqualTo(100_000);
        assertThat(amounts.vatableSalesCentavos()).isZero();
        assertThat(amounts.totalDueCentavos()).isEqualTo(96_000);
    }

    @Test
    void anOrderWithNoVatableLineReportsNoVatAtAll() {
        ReceiptAmounts amounts = ReceiptAmounts.of(snapshot(50_000, 0, 0, 0, 0, 0, 50_000),
                List.of(line(50_000, TaxTreatment.VAT_EXEMPT, false)));

        assertThat(amounts.vatableSalesCentavos()).isZero();
        assertThat(amounts.vatAmountCentavos()).isZero();
        assertThat(amounts.vatExemptSalesCentavos()).isEqualTo(50_000);
    }

    @Test
    void theVatOfSeveralLinesIsRoundedOnceAndNeverRedivided() {
        // Three one-centavo VATable lines: summed exactly at scale 6, then rounded once, as the statutory
        // calculator does. Dividing the total instead would be the same here and wrong elsewhere; what this
        // pins is that the VAT is the remainder, so the two parts always add up to the gross.
        ReceiptAmounts amounts = ReceiptAmounts.of(snapshot(3, 0, 0, 0, 0, 0, 3), List.of(
                line(1, TaxTreatment.VATABLE, false),
                line(1, TaxTreatment.VATABLE, false),
                line(1, TaxTreatment.VATABLE, false)));

        assertThat(amounts.vatableSalesCentavos() + amounts.vatAmountCentavos()).isEqualTo(3);
        assertThat(amounts.vatableSalesCentavos()).isEqualTo(3);
        assertThat(amounts.vatAmountCentavos()).isZero();
    }

    @Test
    void aMerchantPromotionReducesTheClassesItLandedOnAndNotTheGross() {
        // P1,120.00 catalog, P120.00 off: the sale is reported net of the promotion and the gross still names
        // what the menu charged.
        ReceiptAmounts amounts = ReceiptAmounts.of(snapshot(112_000, 12_000, 0, 0, 0, 0, 100_000),
                List.of(line(100_000, TaxTreatment.VATABLE, false)));

        assertThat(amounts.grossCentavos()).isEqualTo(112_000);
        assertThat(amounts.merchantDiscountCentavos()).isEqualTo(12_000);
        assertThat(amounts.vatableSalesCentavos()).isEqualTo(89_286);
        assertThat(amounts.vatAmountCentavos()).isEqualTo(10_714);
        assertThat(amounts.totalDueCentavos()).isEqualTo(100_000);
    }

    @Test
    void aNonVatSaleReportsEverythingAsNonVatSales() {
        ReceiptAmounts amounts = ReceiptAmounts.of(
                new Snapshot(VatRegistration.NON_VAT, 112_000, 0, 112_000, 112_000, 0, 22_400, 89_600),
                List.of(line(112_000, TaxTreatment.VATABLE, true)));

        assertThat(amounts.nonVatSalesCentavos()).isEqualTo(112_000);
        assertThat(amounts.vatableSalesCentavos()).isZero();
        assertThat(amounts.vatAmountCentavos()).isZero();
        assertThat(amounts.vatExemptSalesCentavos()).isZero();
        assertThat(amounts.zeroRatedSalesCentavos()).isZero();
        assertThat(amounts.statutoryDiscountCentavos()).isEqualTo(22_400);
        assertThat(amounts.totalDueCentavos()).isEqualTo(89_600);
    }

    @Test
    void framesThatDoNotAddUpAreRefusedRatherThanPrinted() {
        // Lines that do not add up to the charged amount, and a claimed total the lines do not support: both can
        // only mean the frozen rows disagree, and a document that does not add up is worse than a failure.
        assertThatThrownBy(() -> ReceiptAmounts.of(snapshot(112_000, 0, 0, 0, 0, 0, 112_000),
                List.of(line(100_000, TaxTreatment.VATABLE, false))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("do not add up");
        assertThatThrownBy(() -> ReceiptAmounts.of(snapshot(112_000, 0, 112_000, 100_000, 12_000, 20_000, 80_000),
                List.of(line(112_000, TaxTreatment.VATABLE, false))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("claim");
        assertThatThrownBy(() -> new ReceiptAmounts(100, 0, 0, 50, 6, 0, 0, 0, 0, 100))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("reconcile");
        assertThatThrownBy(() -> new ReceiptAmounts(100, 0, 0, 50, 6, 0, 0, 44, 0, 100))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("non-VAT");
    }

    // ----------------------------------------------------------------------------------- service charge

    @Test
    void aServiceChargeIsReportedUnderVatableSalesAndItsVat() {
        // A 1,120.00 VATable sale with a 112.00 service charge on it: both are VAT-inclusive, so the receipt
        // reports 1,100.00 of net sales and 132.00 of VAT, and the total due is 1,232.00.
        ReceiptAmounts amounts = ReceiptAmounts.of(
                snapshot(112_000, 0, 0, 0, 0, 0, 112_000, 11_200),
                List.of(line(112_000, TaxTreatment.VATABLE, false)));

        assertThat(amounts.serviceChargeCentavos()).isEqualTo(11_200);
        assertThat(amounts.vatableSalesCentavos()).isEqualTo(110_000);
        assertThat(amounts.vatAmountCentavos()).isEqualTo(13_200);
        assertThat(amounts.totalDueCentavos()).isEqualTo(123_200);
        assertThat(amounts.vatableSalesCentavos() + amounts.vatAmountCentavos())
                .as("the one rounding leaves no residue to allocate").isEqualTo(123_200);
    }

    @Test
    void aClaimNeverExemptsTheServiceChargeSoItsVatStays() {
        // 1,120.00 VATable to a Senior: 120.00 of VAT removed, 200.00 discount, 800.00 payable. The 80.00
        // service charge on that is still a VATable sale of its own, so it keeps its VAT.
        ReceiptAmounts amounts = ReceiptAmounts.of(
                snapshot(112_000, 0, 112_000, 100_000, 12_000, 20_000, 80_000, 8_000),
                List.of(line(112_000, TaxTreatment.VATABLE, true)));

        assertThat(amounts.serviceChargeCentavos()).isEqualTo(8_000);
        assertThat(amounts.vatableSalesCentavos()).isEqualTo(7_143);
        assertThat(amounts.vatAmountCentavos()).isEqualTo(857);
        assertThat(amounts.vatExemptSalesCentavos())
                .as("the claimed food keeps its own exempt base").isEqualTo(100_000);
        assertThat(amounts.totalDueCentavos()).isEqualTo(88_000);
    }

    @Test
    void aNonVatRestaurantReportsItsServiceChargeUnderNonVatSales() {
        ReceiptAmounts amounts = ReceiptAmounts.of(
                new Snapshot(VatRegistration.NON_VAT, 100_000, 0, 0, 0, 0, 0, 100_000, 10_000),
                List.of(line(100_000, TaxTreatment.VATABLE, false)));

        assertThat(amounts.serviceChargeCentavos()).isEqualTo(10_000);
        assertThat(amounts.nonVatSalesCentavos()).isEqualTo(110_000);
        assertThat(amounts.vatableSalesCentavos()).isZero();
        assertThat(amounts.vatAmountCentavos()).isZero();
        assertThat(amounts.totalDueCentavos()).isEqualTo(110_000);
    }

    @Test
    void aCreditNoteCreditsTheServiceChargeToTheClassItWasReportedUnder() {
        // Half the order goes back: 560.00 of food and 56.00 of the service charge.
        Refund refund = new Refund(61_600, 56_000, 0, 0, 0, 5_600);

        ReceiptAmounts fromLines = ReceiptAmounts.creditNoteFromLines(VatRegistration.VAT_REGISTERED, refund,
                List.of(line(56_000, TaxTreatment.VATABLE, false)));
        ReceiptAmounts fromMix = ReceiptAmounts.creditNoteFromMix(VatRegistration.VAT_REGISTERED, refund,
                ReceiptAmounts.of(snapshot(112_000, 0, 0, 0, 0, 0, 112_000, 11_200),
                        List.of(line(112_000, TaxTreatment.VATABLE, false))));

        assertThat(fromLines.serviceChargeCentavos()).isEqualTo(5_600);
        assertThat(fromLines.vatableSalesCentavos()).isEqualTo(55_000);
        assertThat(fromLines.vatAmountCentavos()).isEqualTo(6_600);
        assertThat(fromLines.totalDueCentavos()).isEqualTo(61_600);
        assertThat(fromMix.totalDueCentavos()).isEqualTo(61_600);
        assertThat(fromMix.serviceChargeCentavos()).isEqualTo(5_600);
    }

    @Test
    void aServiceChargeLargerThanTheTotalItIsPartOfIsAFault() {
        assertThatThrownBy(() -> new ReceiptAmounts(100, 0, 200, 100, 12, 0, 0, 0, 0, 112))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("service charge");
    }

    // ------------------------------------------------------------------------------------ credit notes

    @Test
    void aByLineRefundOfAZeroRatedDishCreditsZeroRatedSalesOnly() {
        Refund refund = new Refund(20_000, 20_000, 0, 0, 0);

        ReceiptAmounts credit = ReceiptAmounts.creditNoteFromLines(VatRegistration.VAT_REGISTERED, refund,
                List.of(line(20_000, TaxTreatment.ZERO_RATED, false)));

        assertThat(credit.zeroRatedSalesCentavos()).isEqualTo(20_000);
        assertThat(credit.vatableSalesCentavos()).isZero();
        assertThat(credit.vatAmountCentavos()).isZero();
        assertThat(credit.vatExemptSalesCentavos()).isZero();
        assertThat(credit.totalDueCentavos()).isEqualTo(20_000);
    }

    @Test
    void aByLineRefundOfAVatableDishGivesBackItsVatToo() {
        Refund refund = new Refund(112_000, 112_000, 0, 0, 0);

        ReceiptAmounts credit = ReceiptAmounts.creditNoteFromLines(VatRegistration.VAT_REGISTERED, refund,
                List.of(line(112_000, TaxTreatment.VATABLE, false)));

        assertThat(credit.vatableSalesCentavos()).isEqualTo(100_000);
        assertThat(credit.vatAmountCentavos()).isEqualTo(12_000);
    }

    @Test
    void aFullRefundTakesItsClassesFromTheReceiptsOwnMixClassForClass() {
        // H5: a full or by-amount refund names no line, so there is nothing to classify from.
        ReceiptAmounts receipt = ReceiptAmounts.of(snapshot(162_000, 0, 0, 0, 0, 0, 162_000), List.of(
                line(112_000, TaxTreatment.VATABLE, false),
                line(30_000, TaxTreatment.VAT_EXEMPT, false),
                line(20_000, TaxTreatment.ZERO_RATED, false)));
        Refund refund = new Refund(162_000, 162_000, 0, 0, 0);

        ReceiptAmounts credit = ReceiptAmounts.creditNoteFromMix(VatRegistration.VAT_REGISTERED, refund, receipt);

        assertThat(credit.vatableSalesCentavos()).isEqualTo(receipt.vatableSalesCentavos());
        assertThat(credit.vatAmountCentavos()).isEqualTo(receipt.vatAmountCentavos());
        assertThat(credit.vatExemptSalesCentavos()).isEqualTo(receipt.vatExemptSalesCentavos());
        assertThat(credit.zeroRatedSalesCentavos()).isEqualTo(receipt.zeroRatedSalesCentavos());
        assertThat(credit.totalDueCentavos()).isEqualTo(162_000);
    }

    @Test
    void aPartialByAmountRefundAllocatesAcrossTheMixWithNoResidue() {
        ReceiptAmounts receipt = ReceiptAmounts.of(snapshot(162_000, 0, 0, 0, 0, 0, 162_000), List.of(
                line(112_000, TaxTreatment.VATABLE, false),
                line(30_000, TaxTreatment.VAT_EXEMPT, false),
                line(20_000, TaxTreatment.ZERO_RATED, false)));
        Refund refund = new Refund(50_001, 50_001, 0, 0, 0);

        ReceiptAmounts credit = ReceiptAmounts.creditNoteFromMix(VatRegistration.VAT_REGISTERED, refund, receipt);

        assertThat(credit.vatableSalesCentavos() + credit.vatAmountCentavos() + credit.vatExemptSalesCentavos()
                + credit.zeroRatedSalesCentavos()).isEqualTo(50_001);
        assertThat(credit.totalDueCentavos()).isEqualTo(50_001);
    }

    @Test
    void aCreditNoteOfAStatutoryOrderStatesTheVatThatWentBack() {
        // The claim had removed P120.00 of VAT from this line; refunding it gives the discount back too.
        Refund refund = new Refund(80_000, 112_000, 0, 12_000, 20_000);

        ReceiptAmounts credit = ReceiptAmounts.creditNoteFromLines(VatRegistration.VAT_REGISTERED, refund,
                List.of(line(112_000, TaxTreatment.VATABLE, true)));

        assertThat(credit.vatExemptSalesCentavos()).isEqualTo(100_000);
        assertThat(credit.vatableSalesCentavos()).isZero();
        assertThat(credit.statutoryDiscountCentavos()).isEqualTo(20_000);
        assertThat(credit.totalDueCentavos()).isEqualTo(80_000);
    }

    @Test
    void aNonVatCreditNoteCreditsNonVatSales() {
        Refund refund = new Refund(89_600, 112_000, 0, 0, 22_400);

        ReceiptAmounts credit = ReceiptAmounts.creditNoteFromMix(VatRegistration.NON_VAT, refund,
                new ReceiptAmounts(112_000, 0, 0, 0, 0, 0, 0, 112_000, 22_400, 89_600));

        assertThat(credit.nonVatSalesCentavos()).isEqualTo(112_000);
        assertThat(credit.totalDueCentavos()).isEqualTo(89_600);
    }

    private static Snapshot snapshot(long gross, long merchantDiscount, long eligibleGross, long eligibleBase,
            long vatExempt, long statutoryDiscount, long payable) {
        return new Snapshot(VatRegistration.VAT_REGISTERED, gross, merchantDiscount, eligibleGross, eligibleBase,
                vatExempt, statutoryDiscount, payable);
    }

    private static Snapshot snapshot(long gross, long merchantDiscount, long eligibleGross, long eligibleBase,
            long vatExempt, long statutoryDiscount, long payable, long serviceCharge) {
        return new Snapshot(VatRegistration.VAT_REGISTERED, gross, merchantDiscount, eligibleGross, eligibleBase,
                vatExempt, statutoryDiscount, payable, serviceCharge);
    }

    private static Line line(long net, TaxTreatment treatment, boolean claimApplied) {
        return new Line(net, treatment, claimApplied);
    }
}
