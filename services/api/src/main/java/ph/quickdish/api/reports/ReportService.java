package ph.quickdish.api.reports;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.reports.ReportViews.PaymentReport;
import ph.quickdish.api.reports.ReportViews.SalesBreakdownPage;
import ph.quickdish.api.reports.ReportViews.SalesBreakdownRow;
import ph.quickdish.api.reports.ReportViews.SalesDay;
import ph.quickdish.api.reports.ReportViews.SalesReport;
import ph.quickdish.api.reports.ReportViews.SalesTotals;
import ph.quickdish.api.reports.ReportViews.StatutoryDay;
import ph.quickdish.api.reports.ReportViews.StatutoryReport;
import ph.quickdish.api.reports.ReportViews.StatutoryTotals;

/**
 * Read-only sales, payment and statutory reporting for one restaurant's administrators. The restaurant always comes
 * from the access token; no parameter can select another, and {@code KITCHEN} reaches none of it.
 *
 * <p>The window's totals are summed from the report's own day rows rather than queried a second time, so "the days
 * add up to the total" is true by construction instead of being an invariant two statements have to keep. Days with
 * no confirmed payment are filled in as zeros, because an owner reading a week needs to see the quiet Tuesday.
 */
@Service
@PreAuthorize("hasAuthority('PERM_REPORT_READ')")
public class ReportService {

    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 100;

    private final ReportQuery queries;

    ReportService(ReportQuery queries) {
        this.queries = queries;
    }

    @Transactional(readOnly = true)
    public SalesReport sales(LocalDate from, LocalDate to) {
        ReportRange range = ReportRange.of(from, to);
        TenantId tenant = TenantContext.requireTenantId();
        List<SalesDay> days = fillSalesDays(range, queries.dailySales(tenant, range));
        SalesTotals totals = SalesTotals.ZERO;
        for (SalesDay day : days) {
            totals = totals.plus(day.totals());
        }
        // The open-tab count is a figure about now rather than about any day in the window, and the unpaid
        // remainder belongs to the close rather than to the sale, so both are added once to the window's totals
        // instead of being spread over its day rows.
        ReportQuery.TabFigures tabs = queries.tabFigures(tenant, range);
        totals = totals.withTabs(tabs.openTabCount(), tabs.unsettledCentavos());
        return new SalesReport(range.view(), totals, days, queries.receiptedOrderCount(tenant, range));
    }

    @Transactional(readOnly = true)
    public SalesBreakdownPage breakdown(LocalDate from, LocalDate to, SalesDimension dimension, int page, int size) {
        if (dimension == null) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "dimension is required.");
        }
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST,
                    "page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        ReportRange range = ReportRange.of(from, to);
        TenantId tenant = TenantContext.requireTenantId();
        long net = queries.breakdownNet(tenant, range, dimension);
        long totalRows = queries.breakdownRowCount(tenant, range, dimension);
        List<SalesBreakdownRow> rows = queries.breakdown(tenant, range, dimension, net, page, size);
        return new SalesBreakdownPage(range.view(), dimension, rows, page, size, totalRows, net);
    }

    @Transactional(readOnly = true)
    public PaymentReport payments(LocalDate from, LocalDate to) {
        ReportRange range = ReportRange.of(from, to);
        TenantId tenant = TenantContext.requireTenantId();
        ReportQuery.Collected collected = queries.collected(tenant, range);
        return new PaymentReport(range.view(), queries.paymentStatuses(tenant, range),
                queries.paymentMethods(tenant, range), queries.refundStatuses(tenant, range),
                queries.paymentAttemptCount(tenant, range), collected.collectedCentavos(),
                collected.refundedCentavos(), collected.refundPendingCentavos());
    }

    @Transactional(readOnly = true)
    public StatutoryReport statutoryDiscounts(LocalDate from, LocalDate to) {
        ReportRange range = ReportRange.of(from, to);
        TenantId tenant = TenantContext.requireTenantId();
        List<StatutoryDay> days = fillStatutoryDays(range, queries.statutoryDays(tenant, range));
        StatutoryTotals totals = StatutoryTotals.ZERO;
        for (StatutoryDay day : days) {
            totals = totals.plus(day.totals());
        }
        return new StatutoryReport(range.view(), totals, queries.statutoryClaims(tenant, range), days);
    }

    private static List<SalesDay> fillSalesDays(ReportRange range, List<SalesDay> measured) {
        Map<LocalDate, SalesTotals> byDate = new HashMap<>();
        measured.forEach(day -> byDate.put(day.date(), day.totals()));
        List<SalesDay> days = new ArrayList<>(range.days());
        for (LocalDate date : range.eachDay()) {
            days.add(new SalesDay(date, byDate.getOrDefault(date, SalesTotals.ZERO)));
        }
        return List.copyOf(days);
    }

    private static List<StatutoryDay> fillStatutoryDays(ReportRange range, List<StatutoryDay> measured) {
        Map<LocalDate, StatutoryTotals> byDate = new HashMap<>();
        measured.forEach(day -> byDate.put(day.date(), day.totals()));
        List<StatutoryDay> days = new ArrayList<>(range.days());
        for (LocalDate date : range.eachDay()) {
            days.add(new StatutoryDay(date, byDate.getOrDefault(date, StatutoryTotals.ZERO)));
        }
        return List.copyOf(days);
    }
}
