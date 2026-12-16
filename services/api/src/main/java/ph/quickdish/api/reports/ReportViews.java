package ph.quickdish.api.reports;

import java.time.LocalDate;
import java.util.List;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.payment.PaymentStatus;
import ph.quickdish.api.payment.RefundStatus;

/**
 * Every response of the Reports feature. All amounts are whole PHP centavos, as everywhere else in this service;
 * the decimal form exists only in a CSV cell. No view carries a tenant id, an order id, a provider identifier, a
 * customer name or an ID reference: a report is a set of totals, and the one screen where a person reviews an
 * individual claim already shows that claim.
 */
final class ReportViews {

    private static final String CURRENCY = "PHP";

    private ReportViews() {
    }

    /** The window a report covers, stated back so a downloaded file names its own scope. */
    record RangeView(LocalDate from, LocalDate to, String timeZone, int days) {
    }

    /**
     * One window's sales.
     *
     * @param serviceChargeCentavos service charge collected on these orders, as each order snapshotted it. It is
     *        part of what was charged and so part of net sales, never a deduction from it
     * @param vatableSalesCentavos and the four tax amounts after it cover the receipted orders only, because they
     *        are summed from the frozen receipt rows rather than recomputed
     */
    record SalesTotals(long grossCentavos, long merchantDiscountCentavos, long statutoryDiscountCentavos,
            long seniorDiscountCentavos, long pwdDiscountCentavos, long serviceChargeCentavos,
            long vatableSalesCentavos, long vatAmountCentavos,
            long vatExemptSalesCentavos, long zeroRatedSalesCentavos, long nonVatSalesCentavos,
            long refundedCentavos, long refundPendingCentavos, long netSalesCentavos, long paidOrderCount,
            long averageOrderValueCentavos, long tabsSettledCentavos, long tabsUnsettledCentavos,
            long openTabCount) {

        static final SalesTotals ZERO =
                new SalesTotals(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

        /** The sum of two windows, used to build the report's totals from its own days so the two always agree. */
        SalesTotals plus(SalesTotals other) {
            return new SalesTotals(grossCentavos + other.grossCentavos,
                    merchantDiscountCentavos + other.merchantDiscountCentavos,
                    statutoryDiscountCentavos + other.statutoryDiscountCentavos,
                    seniorDiscountCentavos + other.seniorDiscountCentavos,
                    pwdDiscountCentavos + other.pwdDiscountCentavos,
                    serviceChargeCentavos + other.serviceChargeCentavos,
                    vatableSalesCentavos + other.vatableSalesCentavos,
                    vatAmountCentavos + other.vatAmountCentavos,
                    vatExemptSalesCentavos + other.vatExemptSalesCentavos,
                    zeroRatedSalesCentavos + other.zeroRatedSalesCentavos,
                    nonVatSalesCentavos + other.nonVatSalesCentavos,
                    refundedCentavos + other.refundedCentavos,
                    refundPendingCentavos + other.refundPendingCentavos,
                    netSalesCentavos + other.netSalesCentavos,
                    paidOrderCount + other.paidOrderCount,
                    averageOrderValue(netSalesCentavos + other.netSalesCentavos,
                            paidOrderCount + other.paidOrderCount),
                    tabsSettledCentavos + other.tabsSettledCentavos,
                    tabsUnsettledCentavos + other.tabsUnsettledCentavos,
                    Math.max(openTabCount, other.openTabCount));
        }

        /**
         * The same totals with the window's tab figures on them. They are set once, by the report, because
         * neither is a property of a day: the open count is about now, and an unpaid remainder belongs to the
         * close rather than to any sale underneath it.
         */
        SalesTotals withTabs(long openTabCount, long tabsUnsettledCentavos) {
            return new SalesTotals(grossCentavos, merchantDiscountCentavos, statutoryDiscountCentavos,
                    seniorDiscountCentavos, pwdDiscountCentavos, serviceChargeCentavos, vatableSalesCentavos,
                    vatAmountCentavos, vatExemptSalesCentavos, zeroRatedSalesCentavos, nonVatSalesCentavos,
                    refundedCentavos, refundPendingCentavos, netSalesCentavos, paidOrderCount,
                    averageOrderValueCentavos, tabsSettledCentavos, tabsUnsettledCentavos, openTabCount);
        }
        /** Net sales per paid order, rounded half up, or zero when there were none. */
        static long averageOrderValue(long netSalesCentavos, long paidOrderCount) {
            if (paidOrderCount <= 0) {
                return 0;
            }
            return Math.floorDiv(netSalesCentavos * 2 + paidOrderCount, paidOrderCount * 2);
        }
    }

    record SalesDay(LocalDate date, SalesTotals totals) {
    }

    record SalesReport(RangeView range, SalesTotals totals, List<SalesDay> days, long receiptedOrderCount,
            long pendingReceiptCount, boolean serviceChargeSupported, String currency) {

        SalesReport(RangeView range, SalesTotals totals, List<SalesDay> days, long receiptedOrderCount) {
            // Service charge is a feature of this product, so the flag is a constant true and
            // totals.serviceChargeCentavos is a real column that reads zero for a restaurant charging none.
            this(range, totals, days, receiptedOrderCount,
                    Math.max(0, totals.paidOrderCount() - receiptedOrderCount), true, CURRENCY);
        }
    }

    /**
     * One row of a breakdown.
     *
     * @param quantity units sold, which only the item dimension counts; every other dimension is null
     */
    record SalesBreakdownRow(String label, long paidOrderCount, Long quantity, long grossCentavos,
            long discountCentavos, long netCentavos, int shareBasisPoints) {
    }

    record SalesBreakdownPage(RangeView range, SalesDimension dimension, List<SalesBreakdownRow> rows, int page,
            int size, long totalRows, int totalPages, long netCentavos, String currency) {

        SalesBreakdownPage(RangeView range, SalesDimension dimension, List<SalesBreakdownRow> rows, int page,
                int size, long totalRows, long netCentavos) {
            this(range, dimension, rows, page, size, totalRows,
                    size <= 0 ? 0 : (int) ((totalRows + size - 1) / size), netCentavos, CURRENCY);
        }
    }

    record PaymentStatusRow(PaymentStatus status, long count, long amountCentavos) {
    }

    record PaymentMethodRow(String method, long paidCount, long collectedCentavos, long refundedCentavos,
            long netCentavos) {
    }

    record RefundStatusRow(RefundStatus status, long count, long amountCentavos) {
    }

    record PaymentReport(RangeView range, List<PaymentStatusRow> statuses, List<PaymentMethodRow> methods,
            List<RefundStatusRow> refunds, long attemptCount, long collectedCentavos, long refundedCentavos,
            long refundPendingCentavos, long netCollectedCentavos, boolean providerFeesAvailable,
            boolean payoutDataAvailable, String currency) {

        PaymentReport(RangeView range, List<PaymentStatusRow> statuses, List<PaymentMethodRow> methods,
                List<RefundStatusRow> refunds, long attemptCount, long collectedCentavos, long refundedCentavos,
                long refundPendingCentavos) {
            // QuickDish holds no provider fee and no settlement record, so both flags are constant false and no
            // fee or payout amount is stated anywhere in this report.
            this(range, statuses, methods, refunds, attemptCount, collectedCentavos, refundedCentavos,
                    refundPendingCentavos, collectedCentavos - refundedCentavos, false, false, CURRENCY);
        }
    }

    record StatutoryClaimRow(StatutoryClaimType claimType, StatutoryClaimStatus status, long claimCount,
            long discountCentavos, long vatExemptCentavos) {
    }

    record StatutoryTotals(long claimCount, long verifiedCount, long pendingCount, long rejectedCount,
            long discountCentavos, long vatExemptCentavos) {

        static final StatutoryTotals ZERO = new StatutoryTotals(0, 0, 0, 0, 0, 0);

        StatutoryTotals plus(StatutoryTotals other) {
            return new StatutoryTotals(claimCount + other.claimCount, verifiedCount + other.verifiedCount,
                    pendingCount + other.pendingCount, rejectedCount + other.rejectedCount,
                    discountCentavos + other.discountCentavos, vatExemptCentavos + other.vatExemptCentavos);
        }
    }

    record StatutoryDay(LocalDate date, StatutoryTotals totals) {
    }

    record StatutoryReport(RangeView range, StatutoryTotals totals, List<StatutoryClaimRow> claims,
            List<StatutoryDay> days, String currency) {

        StatutoryReport(RangeView range, StatutoryTotals totals, List<StatutoryClaimRow> claims,
                List<StatutoryDay> days) {
            this(range, totals, claims, days, CURRENCY);
        }
    }
}
