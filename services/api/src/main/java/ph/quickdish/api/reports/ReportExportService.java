package ph.quickdish.api.reports;

import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.observability.RequestIdFilter;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.reports.ReportViews.PaymentMethodRow;
import ph.quickdish.api.reports.ReportViews.PaymentReport;
import ph.quickdish.api.reports.ReportViews.PaymentStatusRow;
import ph.quickdish.api.reports.ReportViews.RefundStatusRow;
import ph.quickdish.api.reports.ReportViews.SalesDay;
import ph.quickdish.api.reports.ReportViews.SalesReport;
import ph.quickdish.api.reports.ReportViews.SalesTotals;
import ph.quickdish.api.reports.ReportViews.StatutoryClaimRow;
import ph.quickdish.api.reports.ReportViews.StatutoryDay;
import ph.quickdish.api.reports.ReportViews.StatutoryReport;
import ph.quickdish.api.reports.ReportViews.StatutoryTotals;

/**
 * Generates each report's CSV and writes it to the response as it is read.
 *
 * <p>The row count is checked before a single byte is written: over {@link #MAX_ROWS} the export is refused with a
 * {@code 409}, because a financial file that was truncated silently looks complete and is not. That cap is also
 * what bounds the memory one export costs: rows are handed to the writer one at a time, but the JDBC driver
 * buffers the whole result set first, so the callback shapes when a row is written and not how many are held.
 * Making the driver stream as well would need a fetch size set on the statement.
 *
 * <p>Each export leaves one log line: which report, which window, how many rows and under which request id. The
 * restaurant is not named in it: a raw tenant identifier in a log is a tenant identifier anyone who reads the
 * logs can correlate, and the request id already ties the line to the call that made it. There is no staff
 * email, no display name, no customer name and no order token in it either. It is a log line rather than a row
 * because this product has no staff audit table yet; when it gains one, this is the event it records.
 */
@Service
@PreAuthorize("hasAuthority('PERM_REPORT_EXPORT')")
public class ReportExportService {

    /** The most rows one export may hold. The bounded date range keeps every report but the item cut far below it. */
    public static final int MAX_ROWS = 50_000;

    /** The stable slug a client branches on when an export is refused for its size. */
    static final String TOO_LARGE = "report-export-too-large";

    private static final Logger LOG = LoggerFactory.getLogger(ReportExportService.class);

    private final ReportService reports;
    private final ReportQuery queries;

    ReportExportService(ReportService reports, ReportQuery queries) {
        this.reports = reports;
        this.queries = queries;
    }

    /** The filename the browser saves, which is the only place the report's name and window meet. */
    public String filename(String report, LocalDate from, LocalDate to) {
        return "quickdish-" + report + "-" + ReportRange.of(from, to).filenamePart() + ".csv";
    }

    public String breakdownFilename(SalesDimension dimension, LocalDate from, LocalDate to) {
        return filename("sales-by-" + dimension.slug(), from, to);
    }

    @Transactional(readOnly = true)
    public void writeSales(LocalDate from, LocalDate to, CsvSink sink) {
        SalesReport report = reports.sales(from, to);
        refuseOverCap(report.days().size() + 1L);
        ReportCsv csv = new ReportCsv(sink);
        csv.row("Date", "Paid orders", "Gross sales", "Promotion discounts", "Senior discount", "PWD discount",
                "Statutory discounts", "Service charge", "VATable sales", "VAT", "VAT-exempt sales",
                "Zero-rated sales",
                "Non-VAT sales", "Refunds", "Refunds in progress", "Net sales", "Average order value");
        for (SalesDay day : report.days()) {
            salesRow(csv, day.date().toString(), day.totals());
        }
        salesRow(csv, "Total", report.totals());
        csv.finish();
        audit("sales", from, to, report.days().size() + 1L);
    }

    @Transactional(readOnly = true)
    public void writeBreakdown(LocalDate from, LocalDate to, SalesDimension dimension, CsvSink sink) {
        ReportRange range = ReportRange.of(from, to);
        TenantId tenant = TenantContext.requireTenantId();
        long rows = queries.breakdownRowCount(tenant, range, dimension);
        refuseOverCap(rows);
        long net = queries.breakdownNet(tenant, range, dimension);
        ReportCsv csv = new ReportCsv(sink);
        csv.row(dimension.label(), "Paid orders", "Quantity", "Gross sales", "Discounts", "Net sales",
                "Share of net (%)");
        queries.eachBreakdownRow(tenant, range, dimension, net, row -> csv.row(row.label(), row.paidOrderCount(),
                dimension.countsUnits() ? row.quantity() : "", ReportCsv.amount(row.grossCentavos()),
                ReportCsv.amount(row.discountCentavos()), ReportCsv.amount(row.netCentavos()),
                ReportCsv.percent(row.shareBasisPoints())));
        csv.finish();
        audit("sales-by-" + dimension.slug(), from, to, rows);
    }

    @Transactional(readOnly = true)
    public void writePayments(LocalDate from, LocalDate to, CsvSink sink) {
        PaymentReport report = reports.payments(from, to);
        long rows = report.statuses().size() + report.methods().size() + report.refunds().size() + 1L;
        refuseOverCap(rows);
        // One rectangle rather than three stacked blocks: a spreadsheet can filter a Section column, and a file
        // with three different header rows cannot be read by anything as a table.
        ReportCsv csv = new ReportCsv(sink);
        csv.row("Section", "Key", "Count", "Amount", "Refunded", "Net");
        for (PaymentStatusRow status : report.statuses()) {
            csv.row("Payment status", status.status().name(), status.count(),
                    ReportCsv.amount(status.amountCentavos()), "", "");
        }
        for (PaymentMethodRow method : report.methods()) {
            csv.row("Payment method", method.method() == null ? "Unrecorded" : method.method(), method.paidCount(),
                    ReportCsv.amount(method.collectedCentavos()), ReportCsv.amount(method.refundedCentavos()),
                    ReportCsv.amount(method.netCentavos()));
        }
        for (RefundStatusRow refund : report.refunds()) {
            csv.row("Refund status", refund.status().name(), refund.count(),
                    ReportCsv.amount(refund.amountCentavos()), "", "");
        }
        csv.row("Total", "Collected", report.attemptCount(), ReportCsv.amount(report.collectedCentavos()),
                ReportCsv.amount(report.refundedCentavos()), ReportCsv.amount(report.netCollectedCentavos()));
        csv.finish();
        audit("payments", from, to, rows);
    }

    @Transactional(readOnly = true)
    public void writeStatutory(LocalDate from, LocalDate to, CsvSink sink) {
        StatutoryReport report = reports.statutoryDiscounts(from, to);
        long rows = report.days().size() + report.claims().size() + 1L;
        refuseOverCap(rows);
        ReportCsv csv = new ReportCsv(sink);
        csv.row("Section", "Claim type", "Status", "Claims", "Verified", "Pending", "Rejected", "Discount",
                "VAT-exempt sales");
        for (StatutoryClaimRow claim : report.claims()) {
            csv.row("Claim type", claim.claimType().name(), claim.status().name(), claim.claimCount(), "", "", "",
                    ReportCsv.amount(claim.discountCentavos()), ReportCsv.amount(claim.vatExemptCentavos()));
        }
        for (StatutoryDay day : report.days()) {
            statutoryRow(csv, day.date().toString(), day.totals());
        }
        statutoryRow(csv, "Total", report.totals());
        csv.finish();
        audit("statutory-discounts", from, to, rows);
    }

    private static void salesRow(ReportCsv csv, String label, SalesTotals totals) {
        csv.row(label, totals.paidOrderCount(), ReportCsv.amount(totals.grossCentavos()),
                ReportCsv.amount(totals.merchantDiscountCentavos()),
                ReportCsv.amount(totals.seniorDiscountCentavos()), ReportCsv.amount(totals.pwdDiscountCentavos()),
                ReportCsv.amount(totals.statutoryDiscountCentavos()),
                ReportCsv.amount(totals.serviceChargeCentavos()),
                ReportCsv.amount(totals.vatableSalesCentavos()), ReportCsv.amount(totals.vatAmountCentavos()),
                ReportCsv.amount(totals.vatExemptSalesCentavos()),
                ReportCsv.amount(totals.zeroRatedSalesCentavos()), ReportCsv.amount(totals.nonVatSalesCentavos()),
                ReportCsv.amount(totals.refundedCentavos()), ReportCsv.amount(totals.refundPendingCentavos()),
                ReportCsv.amount(totals.netSalesCentavos()),
                ReportCsv.amount(totals.averageOrderValueCentavos()));
    }

    private static void statutoryRow(ReportCsv csv, String label, StatutoryTotals totals) {
        csv.row(label, "", "", totals.claimCount(), totals.verifiedCount(), totals.pendingCount(),
                totals.rejectedCount(), ReportCsv.amount(totals.discountCentavos()),
                ReportCsv.amount(totals.vatExemptCentavos()));
    }

    private static void refuseOverCap(long rows) {
        if (rows > MAX_ROWS) {
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "That export would hold more than " + MAX_ROWS + " rows. Narrow the date range.", TOO_LARGE);
        }
    }

    private static void audit(String report, LocalDate from, LocalDate to, long rows) {
        LOG.info("Report exported report={} from={} to={} rows={} requestId={}", report, from, to, rows,
                MDC.get(RequestIdFilter.MDC_KEY));
    }
}
