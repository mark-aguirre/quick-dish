package ph.quickdish.api.reports;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.discount.ServiceCharge;
import ph.quickdish.api.discount.StatutoryCalculationInput;
import ph.quickdish.api.discount.StatutoryDiscountCalculator;
import ph.quickdish.api.receipt.ReceiptAmounts;
import ph.quickdish.api.reports.ReportViews.SalesTotals;
import ph.quickdish.api.tenant.VatRegistration;

/**
 * One service-charge order priced end to end, so the receipt a diner is handed and the sales row a manager reads
 * state the same money. Both are built from the same frozen amounts the live code builds them from, and the one
 * assertion is that they agree: the receipt's total due is what the report counts as charged, and the report's
 * service-charge column is the receipt's own service-charge line.
 */
class ServiceChargeReconciliationTest {

    private static final int TEN_PERCENT = 1000;

    @Test
    void aReceiptAndASalesRowStateTheSameMoneyForAServiceChargeOrder() {
        // The order: 1,120.00 VAT-inclusive of VATable food with a 300.00 promotion on it, at a VAT-registered
        // restaurant that charges 10 percent.
        long gross = 112_000;
        long merchantDiscount = 30_000;
        long postPromotionGross = gross - merchantDiscount;
        long payable = new StatutoryDiscountCalculator()
                .calculate(new StatutoryCalculationInput(null,
                        List.of(new StatutoryCalculationInput.Line(postPromotionGross, TaxTreatment.VATABLE, true))))
                .payableCentavos();
        long serviceCharge = ServiceCharge.on(payable, TEN_PERCENT);
        long amountDue = payable + serviceCharge;

        ReceiptAmounts receipt = ReceiptAmounts.of(
                new ReceiptAmounts.Snapshot(VatRegistration.VAT_REGISTERED, gross, merchantDiscount, 0, 0, 0, 0,
                        payable, serviceCharge),
                List.of(new ReceiptAmounts.Line(postPromotionGross, TaxTreatment.VATABLE, false)));

        // The sales row of the same single paid order, built exactly as ReportQuery builds it: the charged
        // amount is the payable plus the service charge, and the VAT columns come from the receipt's own rows.
        SalesTotals totals = new SalesTotals(gross, merchantDiscount, 0, 0, 0, serviceCharge,
                receipt.vatableSalesCentavos(), receipt.vatAmountCentavos(), receipt.vatExemptSalesCentavos(),
                receipt.zeroRatedSalesCentavos(), receipt.nonVatSalesCentavos(), 0, 0, amountDue, 1,
                SalesTotals.averageOrderValue(amountDue, 1), 0, 0, 0);

        assertThat(serviceCharge).isEqualTo(8_200);
        assertThat(receipt.totalDueCentavos())
                .as("the receipt's total due is what the report counts as charged")
                .isEqualTo(totals.netSalesCentavos());
        assertThat(receipt.serviceChargeCentavos())
                .as("the report's service-charge column is the receipt's own service-charge line")
                .isEqualTo(totals.serviceChargeCentavos());
        assertThat(totals.vatableSalesCentavos() + totals.vatAmountCentavos() + totals.vatExemptSalesCentavos()
                + totals.zeroRatedSalesCentavos() + totals.nonVatSalesCentavos()
                - totals.statutoryDiscountCentavos())
                .as("the sale classes still add up to what was charged, service charge included")
                .isEqualTo(amountDue);
    }

    @Test
    void aRefundOfTheSameOrderLeavesBothSidesReconcilingAgain() {
        // Half of the order above goes back: 410.00 of food and drink and 41.00 of the service charge.
        long payable = 82_000;
        long serviceCharge = 8_200;
        long refundedFood = 41_000;
        long refundedServiceCharge = ServiceCharge.share(serviceCharge, refundedFood, payable);
        long refunded = refundedFood + refundedServiceCharge;

        SalesTotals totals = new SalesTotals(112_000, 30_000, 0, 0, 0, serviceCharge, 0, 0, 0, 0, 0, refunded, 0,
                payable + serviceCharge - refunded, 1,
                SalesTotals.averageOrderValue(payable + serviceCharge - refunded, 1), 0, 0, 0);

        assertThat(refundedServiceCharge).isEqualTo(4_100);
        assertThat(totals.netSalesCentavos()).isEqualTo(45_100);
        assertThat(totals.netSalesCentavos())
                .as("net sales never go below zero, because a refund never exceeds what was paid")
                .isNotNegative();
    }
}
