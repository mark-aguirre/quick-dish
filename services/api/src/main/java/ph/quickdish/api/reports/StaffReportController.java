package ph.quickdish.api.reports;

import jakarta.servlet.http.HttpServletResponse;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.reports.ReportViews.PaymentReport;
import ph.quickdish.api.reports.ReportViews.SalesBreakdownPage;
import ph.quickdish.api.reports.ReportViews.SalesReport;
import ph.quickdish.api.reports.ReportViews.StatutoryReport;

/**
 * The restaurant's own reports, for {@code ADMIN} staff only: a day's takings are the owner's numbers, the same
 * class of data as the payment list and the tax identity. A kitchen token gets {@code 403}.
 *
 * <p>Transport only: the restaurant comes from the access token, never from a parameter, and both dates are
 * required so an unbounded aggregate cannot be asked for by omission. Nothing here is cached.
 *
 * <p>An export writes straight to the response rather than returning a body, so a long report is streamed from the
 * read transaction instead of being assembled in memory first. The headers are set by the sink, which the export
 * opens only after it has accepted the size of the file.
 */
@RestController
@RequestMapping("/api/staff/v1/reports")
@PreAuthorize("hasAuthority('PERM_REPORT_READ')")
class StaffReportController {

    private static final String CSV_CONTENT_TYPE = "text/csv; charset=utf-8";

    private final ReportService reports;
    private final ReportExportService exports;

    StaffReportController(ReportService reports, ReportExportService exports) {
        this.reports = reports;
        this.exports = exports;
    }

    @GetMapping("/sales")
    ResponseEntity<SalesReport> sales(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return noStore(reports.sales(from, to));
    }

    @GetMapping("/sales/export.csv")
    void exportSales(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            HttpServletResponse response) {
        exports.writeSales(from, to, sink(response, exports.filename("sales", from, to)));
    }

    @GetMapping("/breakdown")
    ResponseEntity<SalesBreakdownPage> breakdown(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam SalesDimension dimension,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "" + ReportService.DEFAULT_PAGE_SIZE) int size) {
        return noStore(reports.breakdown(from, to, dimension, page, size));
    }

    @GetMapping("/breakdown/export.csv")
    void exportBreakdown(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam SalesDimension dimension, HttpServletResponse response) {
        exports.writeBreakdown(from, to, dimension,
                sink(response, exports.breakdownFilename(dimension, from, to)));
    }

    @GetMapping("/payments")
    ResponseEntity<PaymentReport> payments(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return noStore(reports.payments(from, to));
    }

    @GetMapping("/payments/export.csv")
    void exportPayments(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            HttpServletResponse response) {
        exports.writePayments(from, to, sink(response, exports.filename("payments", from, to)));
    }

    @GetMapping("/statutory-discounts")
    ResponseEntity<StatutoryReport> statutoryDiscounts(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return noStore(reports.statutoryDiscounts(from, to));
    }

    @GetMapping("/statutory-discounts/export.csv")
    void exportStatutoryDiscounts(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            HttpServletResponse response) {
        exports.writeStatutory(from, to, sink(response, exports.filename("statutory-discounts", from, to)));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    /**
     * Commits the download headers and hands the body stream to the export. The filename is built here and never
     * from request text, so nothing a caller controls reaches a response header.
     */
    private static CsvSink sink(HttpServletResponse response, String filename) {
        return () -> {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(CSV_CONTENT_TYPE);
            response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"");
            return response.getOutputStream();
        };
    }
}
