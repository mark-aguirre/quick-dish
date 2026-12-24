package ph.quickdish.api.reports;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.payment.PaymentStatus;
import ph.quickdish.api.payment.RefundStatus;
import ph.quickdish.api.reports.ReportViews.PaymentMethodRow;
import ph.quickdish.api.reports.ReportViews.PaymentStatusRow;
import ph.quickdish.api.reports.ReportViews.RefundStatusRow;
import ph.quickdish.api.reports.ReportViews.SalesBreakdownRow;
import ph.quickdish.api.reports.ReportViews.SalesDay;
import ph.quickdish.api.reports.ReportViews.SalesTotals;
import ph.quickdish.api.reports.ReportViews.StatutoryClaimRow;
import ph.quickdish.api.reports.ReportViews.StatutoryDay;
import ph.quickdish.api.reports.ReportViews.StatutoryTotals;

/**
 * Every aggregate the Reports feature reads, as hand-written SQL scoped by restaurant id in its first predicate.
 *
 * <p>All of it starts from one definition of a sale, the {@code paid} expression below: a payment this restaurant
 * took that reached {@code PAID}, joined to its order and to the frozen {@code CHARGE} calculation the payment was
 * bound to. {@code payments_paid_has_paid_at} guarantees the business date exists. The money is the
 * snapshot's, never today's catalog's and never {@code orders.total_centavos} (the pre-discount cart), so a report
 * total is the sum of the same numbers the receipts printed.
 *
 * <p><strong>One row per tender, not per sale.</strong> {@code V42} narrowed the live-state unique indexes, so a bill
 * may now carry several {@code PAID} payments and {@code paid} several rows for one sale. Every figure is therefore
 * summed over exactly one of the two:
 * <ul>
 *   <li><em>money that moved</em> — {@code amount_centavos} and the payment-method split — is summed over every row,
 *       which is what makes a cash-plus-card sale appear once under each rail;</li>
 *   <li><em>what was sold</em> — the gross, the discounts, the service charge, the VAT classes read from the frozen
 *       receipt, and every count of sales — is summed over {@code tender_seq = 1} only, the bill's first tender, so
 *       one sale is counted once however many tenders settled it.</li>
 * </ul>
 * On an undivided sale, which is every sale nobody split, {@code tender_seq} is always 1 and every figure is the
 * figure it always was. Refunds are joined by {@code payment_id} rather than by subject for the same reason: a
 * refund already targets one tender, so joining it to the bill would count it once per tender.
 *
 * <p>The VAT amounts come from the frozen {@code receipts} rows rather than being recomputed, which makes the tax
 * block identical to the issued documents by definition instead of by a second implementation that could drift. A
 * sale whose receipt is not yet issued is therefore in the sales figures and not in the VAT ones, which is what
 * {@code pendingReceiptCount} tells the reader.
 *
 * <p>This feature owns no table. It reads other features' tables deliberately, which is what a report is; it holds
 * no entity and no Spring Data repository, so it cannot reach another feature's persistence types at all.
 */
@Service
class ReportQuery {

    /**
     * The window's confirmed sales. Also carries the business date and hour, so every grouping uses the same
     * restaurant-local clock as the order numbers and the receipts.
     */
    private static final String PAID = """
            with paid as (
                select o.id                                                   as subject_id,
                       o.id                                                   as order_id,
                       null::uuid                                             as tab_share_id,
                       p.id                                                   as payment_id,
                       row_number() over (partition by p.restaurant_id, p.order_id
                                          order by p.paid_at, p.id)            as tender_seq,
                       (p.paid_at at time zone 'Asia/Manila')::date           as business_date,
                       extract(hour from (p.paid_at at time zone 'Asia/Manila'))::int as business_hour,
                       p.payment_method,
                       p.amount_centavos,
                       o.table_label,
                       o.chair_label,
                       cs.gross_centavos,
                       cs.merchant_discount_centavos,
                       cs.discount_centavos,
                       cs.vat_exempt_centavos,
                       cs.payable_centavos,
                       o.service_charge_centavos,
                       cs.claim_type
                  from payments p
                  join orders o
                    on o.restaurant_id = p.restaurant_id and o.id = p.order_id
                  join calculation_snapshots cs
                    on cs.restaurant_id = o.restaurant_id and cs.id = o.frozen_calculation_snapshot_id
                 where p.restaurant_id = :tenant
                   and p.status = 'PAID'
                   and p.paid_at >= :from
                   and p.paid_at < :until
                union all
                select s.id                                                   as subject_id,
                       null::uuid                                             as order_id,
                       s.id                                                   as tab_share_id,
                       p.id                                                   as payment_id,
                       row_number() over (partition by p.restaurant_id, p.tab_share_id
                                          order by p.paid_at, p.id)            as tender_seq,
                       (p.paid_at at time zone 'Asia/Manila')::date           as business_date,
                       extract(hour from (p.paid_at at time zone 'Asia/Manila'))::int as business_hour,
                       p.payment_method,
                       p.amount_centavos,
                       t.table_label,
                       s.chair_label,
                       cs.gross_centavos,
                       cs.merchant_discount_centavos,
                       cs.discount_centavos,
                       cs.vat_exempt_centavos,
                       cs.payable_centavos,
                       s.service_charge_centavos,
                       cs.claim_type
                  from payments p
                  join tab_shares s
                    on s.restaurant_id = p.restaurant_id and s.id = p.tab_share_id
                  join tabs t on t.restaurant_id = s.restaurant_id and t.id = s.tab_id
                  join calculation_snapshots cs
                    on cs.restaurant_id = s.restaurant_id and cs.id = s.calculation_snapshot_id
                 where p.restaurant_id = :tenant
                   and p.status = 'PAID'
                   and p.paid_at >= :from
                   and p.paid_at < :until
            )
            """;

    /**
     * What went back against those sales, per order. A {@code FAILED} refund is in neither column: counting it
     * would state money returned that did not, the same rule the receipt applies to a credit note.
     */
    private static final String REFUNDS = """
            , refunds as (
                select r.payment_id,
                       coalesce(sum(r.amount_centavos) filter (where r.status = 'SUCCEEDED'), 0)
                           as refunded_centavos,
                       coalesce(sum(r.amount_centavos) filter (where r.status in ('REQUESTED', 'PENDING')), 0)
                           as refund_pending_centavos
                  from order_refunds r
                  join paid pd on pd.payment_id = r.payment_id
                 where r.restaurant_id = :tenant
                 group by r.payment_id
            )
            """;

    /** One row per restaurant-local day that saw a confirmed payment. */
    private static final String DAILY_SALES = PAID + REFUNDS + """
            select pd.business_date,
                   coalesce(sum(pd.gross_centavos) filter (where pd.tender_seq = 1), 0)   as gross_centavos,
                   coalesce(sum(pd.merchant_discount_centavos)
                       filter (where pd.tender_seq = 1), 0)                              as merchant_discount,
                   coalesce(sum(pd.discount_centavos)
                       filter (where pd.tender_seq = 1), 0)                              as statutory_discount,
                   coalesce(sum(pd.discount_centavos) filter (
                       where pd.tender_seq = 1 and pd.claim_type = 'SENIOR_CITIZEN'), 0)  as senior_discount,
                   coalesce(sum(pd.discount_centavos) filter (
                       where pd.tender_seq = 1 and pd.claim_type = 'PWD'), 0)             as pwd_discount,
                   coalesce(sum(pd.service_charge_centavos)
                       filter (where pd.tender_seq = 1), 0)                              as service_charge,
                   coalesce(sum(rc.vatable_sales_centavos)
                       filter (where pd.tender_seq = 1), 0)                              as vatable_sales,
                   coalesce(sum(rc.vat_amount_centavos) filter (where pd.tender_seq = 1), 0) as vat_amount,
                   coalesce(sum(rc.vat_exempt_sales_centavos)
                       filter (where pd.tender_seq = 1), 0)                              as vat_exempt_sales,
                   coalesce(sum(rc.zero_rated_sales_centavos)
                       filter (where pd.tender_seq = 1), 0)                              as zero_rated_sales,
                   coalesce(sum(rc.non_vat_sales_centavos)
                       filter (where pd.tender_seq = 1), 0)                              as non_vat_sales,
                   coalesce(sum(pd.payable_centavos + pd.service_charge_centavos)
                       filter (where pd.tender_seq = 1), 0)                              as charged_centavos,
                   coalesce(sum(rf.refunded_centavos), 0)                                as refunded_centavos,
                   coalesce(sum(rf.refund_pending_centavos), 0)                          as refund_pending_centavos,
                   count(*) filter (where pd.tender_seq = 1)                             as paid_order_count,
                   count(rc.id) filter (where pd.tender_seq = 1)                         as receipted_order_count,
                   coalesce(sum(pd.amount_centavos) filter (where pd.tab_share_id is not null), 0)
                                                                                         as tabs_settled_centavos,
                   0::bigint                                                             as tabs_unsettled_centavos
              from paid pd
              left join refunds rf on rf.payment_id = pd.payment_id
              left join receipts rc on rc.restaurant_id = :tenant
                                   and coalesce(rc.tab_share_id, rc.order_id) = pd.subject_id
             group by pd.business_date
             order by pd.business_date
            """;

    private final JdbcClient jdbc;

    ReportQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<SalesDay> dailySales(TenantId tenant, ReportRange range) {
        return window(tenant, range, DAILY_SALES)
                .query((rs, row) -> {
                    long charged = rs.getLong("charged_centavos");
                    long refunded = rs.getLong("refunded_centavos");
                    long net = charged - refunded;
                    long paidOrders = rs.getLong("paid_order_count");
                    return new SalesDay(rs.getObject("business_date", LocalDate.class),
                            new SalesTotals(rs.getLong("gross_centavos"), rs.getLong("merchant_discount"),
                                    rs.getLong("statutory_discount"), rs.getLong("senior_discount"),
                                    rs.getLong("pwd_discount"), rs.getLong("service_charge"),
                                    rs.getLong("vatable_sales"),
                                    rs.getLong("vat_amount"), rs.getLong("vat_exempt_sales"),
                                    rs.getLong("zero_rated_sales"), rs.getLong("non_vat_sales"), refunded,
                                    rs.getLong("refund_pending_centavos"), net, paidOrders,
                                    SalesTotals.averageOrderValue(net, paidOrders),
                                    // A day's own row carries the money the tabs of that day settled and
                                    // what their closes left unpaid; the open count is a figure about now,
                                    // not about a past day, so it is added once to the report's totals.
                                    rs.getLong("tabs_settled_centavos"),
                                    rs.getLong("tabs_unsettled_centavos"), 0));
                })
                .list();
    }

    /** Paid orders of the window whose receipt is already issued, which is what the VAT amounts are summed from. */
    /**
     * The two tab figures that are about the restaurant rather than about one day: how many bills are still
     * open or settling now, and what the bills closed in this window were never paid. Together with the money
     * the shares did settle they are what lets an owner explain the difference between food served and money
     * collected, which is the one number a walkout and an offline settlement both move.
     */
    @Transactional(readOnly = true)
    public TabFigures tabFigures(TenantId tenant, ReportRange range) {
        return jdbc.sql("""
                select (select count(*) from tabs
                         where restaurant_id = :tenant and status <> 'CLOSED')          as open_tab_count,
                       (select coalesce(sum(unpaid_centavos), 0) from tabs
                         where restaurant_id = :tenant and status = 'CLOSED'
                           and closed_at >= :from and closed_at < :until)                as unsettled_centavos
                """)
                .param("tenant", tenant.value())
                .param("from", range.start())
                .param("until", range.until())
                .query((rs, row) -> new TabFigures(rs.getLong("open_tab_count"),
                        rs.getLong("unsettled_centavos")))
                .single();
    }

    /** What the bills of a window left behind, which no order-shaped figure can express. */
    record TabFigures(long openTabCount, long unsettledCentavos) {
    }
    @Transactional(readOnly = true)
    public long receiptedOrderCount(TenantId tenant, ReportRange range) {
        return window(tenant, range, PAID + """
                select count(rc.id)
                  from paid pd
                  join receipts rc on rc.restaurant_id = :tenant
                              and coalesce(rc.tab_share_id, rc.order_id) = pd.subject_id
                 where pd.tender_seq = 1
                """).query(Long.class).single();
    }

    @Transactional(readOnly = true)
    public long breakdownRowCount(TenantId tenant, ReportRange range, SalesDimension dimension) {
        return window(tenant, range, "select count(*) from (" + breakdownSql(dimension) + ") rows")
                .query(Long.class).single();
    }

    /** One page of a breakdown, with each row's share measured against the whole dimension's net. */
    @Transactional(readOnly = true)
    public List<SalesBreakdownRow> breakdown(TenantId tenant, ReportRange range, SalesDimension dimension,
            long dimensionNetCentavos, int page, int size) {
        return window(tenant, range, breakdownSql(dimension) + " limit :limit offset :offset")
                .param("limit", size)
                .param("offset", (long) page * size)
                .query((rs, row) -> breakdownRow(rs, dimension, dimensionNetCentavos))
                .list();
    }

    /** The net of every row of a dimension, which is what a row's share is a share of. */
    @Transactional(readOnly = true)
    public long breakdownNet(TenantId tenant, ReportRange range, SalesDimension dimension) {
        return window(tenant, range,
                "select coalesce(sum(net_centavos), 0) from (" + breakdownSql(dimension) + ") rows")
                .query(Long.class).single();
    }

    /**
     * Every row of a dimension, handed to the sink one at a time so none of them is collected into a list here.
     * The driver still materialises the result set, so what bounds an export's memory is
     * {@code ReportExportService.MAX_ROWS} rather than this callback.
     */
    @Transactional(readOnly = true)
    public void eachBreakdownRow(TenantId tenant, ReportRange range, SalesDimension dimension,
            long dimensionNetCentavos, java.util.function.Consumer<SalesBreakdownRow> sink) {
        Objects.requireNonNull(sink, "sink");
        RowCallbackHandler handler = rs -> sink.accept(breakdownRow(rs, dimension, dimensionNetCentavos));
        window(tenant, range, breakdownSql(dimension)).query(handler);
    }

    @Transactional(readOnly = true)
    public List<PaymentStatusRow> paymentStatuses(TenantId tenant, ReportRange range) {
        // Attempts are counted by the day the attempt was created: a CREATING or EXPIRED payment has no paid_at,
        // so the sales report's basis cannot describe them.
        return jdbc.sql("""
                select p.status, count(*) as attempt_count, sum(p.amount_centavos) as amount_centavos
                  from payments p
                 where p.restaurant_id = :tenant and p.created_at >= :from and p.created_at < :until
                 group by p.status
                 order by p.status
                """)
                .param("tenant", tenant.value())
                .param("from", range.start())
                .param("until", range.until())
                .query((rs, row) -> new PaymentStatusRow(PaymentStatus.valueOf(rs.getString("status")),
                        rs.getLong("attempt_count"), rs.getLong("amount_centavos")))
                .list();
    }

    @Transactional(readOnly = true)
    public long paymentAttemptCount(TenantId tenant, ReportRange range) {
        return jdbc.sql("""
                select count(*) from payments p
                 where p.restaurant_id = :tenant and p.created_at >= :from and p.created_at < :until
                """)
                .param("tenant", tenant.value())
                .param("from", range.start())
                .param("until", range.until())
                .query(Long.class).single();
    }

    @Transactional(readOnly = true)
    public List<PaymentMethodRow> paymentMethods(TenantId tenant, ReportRange range) {
        return window(tenant, range, PAID + REFUNDS + """
                select pd.payment_method,
                       count(*)                                     as paid_count,
                       sum(pd.amount_centavos)                      as collected_centavos,
                       coalesce(sum(rf.refunded_centavos), 0)       as refunded_centavos
                  from paid pd
                  left join refunds rf on rf.payment_id = pd.payment_id
                 group by pd.payment_method
                 order by collected_centavos desc, pd.payment_method
                """)
                .query((rs, row) -> {
                    long collected = rs.getLong("collected_centavos");
                    long refunded = rs.getLong("refunded_centavos");
                    return new PaymentMethodRow(rs.getString("payment_method"), rs.getLong("paid_count"), collected,
                            refunded, collected - refunded);
                })
                .list();
    }

    @Transactional(readOnly = true)
    public List<RefundStatusRow> refundStatuses(TenantId tenant, ReportRange range) {
        return window(tenant, range, PAID + """
                select r.status, count(*) as refund_count, sum(r.amount_centavos) as amount_centavos
                  from order_refunds r
                  join paid pd on pd.payment_id = r.payment_id
                 where r.restaurant_id = :tenant
                 group by r.status
                 order by r.status
                """)
                .query((rs, row) -> new RefundStatusRow(RefundStatus.valueOf(rs.getString("status")),
                        rs.getLong("refund_count"), rs.getLong("amount_centavos")))
                .list();
    }

    /** The window's collected, refunded and in-flight money, as the reconciliation header states it. */
    @Transactional(readOnly = true)
    public Collected collected(TenantId tenant, ReportRange range) {
        return window(tenant, range, PAID + REFUNDS + """
                select coalesce(sum(pd.amount_centavos), 0)              as collected_centavos,
                       coalesce(sum(rf.refunded_centavos), 0)            as refunded_centavos,
                       coalesce(sum(rf.refund_pending_centavos), 0)      as refund_pending_centavos
                  from paid pd
                  left join refunds rf on rf.payment_id = pd.payment_id
                """)
                .query((rs, row) -> new Collected(rs.getLong("collected_centavos"), rs.getLong("refunded_centavos"),
                        rs.getLong("refund_pending_centavos")))
                .single();
    }

    @Transactional(readOnly = true)
    public List<StatutoryClaimRow> statutoryClaims(TenantId tenant, ReportRange range) {
        return window(tenant, range, PAID + """
                select sc.claim_type,
                       sc.status,
                       count(*)                             as claim_count,
                       sum(pd.discount_centavos)            as discount_centavos,
                       sum(pd.vat_exempt_centavos)          as vat_exempt_centavos
                  from paid pd
                  join statutory_claims sc on sc.restaurant_id = :tenant
                    and coalesce(sc.tab_share_id, sc.order_id) = pd.subject_id
                 where pd.tender_seq = 1
                 group by sc.claim_type, sc.status
                 order by sc.claim_type, sc.status
                """)
                .query((rs, row) -> new StatutoryClaimRow(StatutoryClaimType.valueOf(rs.getString("claim_type")),
                        StatutoryClaimStatus.valueOf(rs.getString("status")), rs.getLong("claim_count"),
                        rs.getLong("discount_centavos"), rs.getLong("vat_exempt_centavos")))
                .list();
    }

    @Transactional(readOnly = true)
    public List<StatutoryDay> statutoryDays(TenantId tenant, ReportRange range) {
        return window(tenant, range, PAID + """
                select pd.business_date,
                       count(*)                                                        as claim_count,
                       count(*) filter (where sc.status = 'VERIFIED')                  as verified_count,
                       count(*) filter (where sc.status = 'PENDING')                   as pending_count,
                       count(*) filter (where sc.status = 'REJECTED')                  as rejected_count,
                       sum(pd.discount_centavos)                                       as discount_centavos,
                       sum(pd.vat_exempt_centavos)                                     as vat_exempt_centavos
                  from paid pd
                  join statutory_claims sc on sc.restaurant_id = :tenant
                    and coalesce(sc.tab_share_id, sc.order_id) = pd.subject_id
                 where pd.tender_seq = 1
                 group by pd.business_date
                 order by pd.business_date
                """)
                .query((rs, row) -> new StatutoryDay(rs.getObject("business_date", LocalDate.class),
                        new StatutoryTotals(rs.getLong("claim_count"), rs.getLong("verified_count"),
                                rs.getLong("pending_count"), rs.getLong("rejected_count"),
                                rs.getLong("discount_centavos"), rs.getLong("vat_exempt_centavos"))))
                .list();
    }

    private JdbcClient.StatementSpec window(TenantId tenant, ReportRange range, String sql) {
        return jdbc.sql(sql)
                .param("tenant", tenant.value())
                .param("from", range.start())
                .param("until", range.until());
    }

    private static SalesBreakdownRow breakdownRow(java.sql.ResultSet rs, SalesDimension dimension,
            long dimensionNetCentavos) throws java.sql.SQLException {
        long net = rs.getLong("net_centavos");
        return new SalesBreakdownRow(rs.getString("label"), rs.getLong("paid_order_count"),
                dimension.countsUnits() ? rs.getLong("quantity") : null, rs.getLong("gross_centavos"),
                rs.getLong("discount_centavos"), net, shareBasisPoints(net, dimensionNetCentavos));
    }

    /** A row's share of its dimension's net, in hundredths of a percent, clamped to the contract's range. */
    private static int shareBasisPoints(long net, long dimensionNetCentavos) {
        if (dimensionNetCentavos <= 0 || net <= 0) {
            return 0;
        }
        long share = Math.round(net * 10_000d / dimensionNetCentavos);
        return (int) Math.min(10_000L, share);
    }

    /**
     * One dimension's grouped rows. The grouping expression is a literal from {@link SalesDimension}, never text
     * from a request, so nothing a caller controls is concatenated into the statement; the window and the tenant
     * are still bound parameters.
     */
    private static String breakdownSql(SalesDimension dimension) {
        if (dimension.lineLevel()) {
            String categoryJoins = dimension == SalesDimension.CATEGORY ? """
                      left join products pr on pr.restaurant_id = i.restaurant_id and pr.id = i.product_id
                      left join categories c on c.restaurant_id = pr.restaurant_id and c.id = pr.category_id
                    """ : "";
            return PAID + """
                        select %s                                     as label,
                           count(distinct i.subject_id)           as paid_order_count,
                           sum(i.quantity)                        as quantity,
                           sum(i.gross_centavos)                  as gross_centavos,
                           sum(i.merchant_discount_centavos)      as discount_centavos,
                           sum(i.gross_centavos) - sum(i.merchant_discount_centavos) as net_centavos
                      from (
                          select pd.subject_id, oi.restaurant_id, oi.product_id, oi.product_name, oi.quantity,
                                 oi.line_total_centavos as gross_centavos, oi.merchant_discount_centavos
                            from paid pd
                            join order_items oi on oi.restaurant_id = :tenant and oi.order_id = pd.order_id
                           where pd.tender_seq = 1
                          union all
                          select pd.subject_id, oi.restaurant_id, oi.product_id, oi.product_name,
                                 coalesce(a.quantity, 0) as quantity, a.gross_centavos,
                                 a.merchant_discount_centavos
                            from paid pd
                            join tab_share_items a
                              on a.restaurant_id = :tenant and a.share_id = pd.tab_share_id
                            join order_items oi on oi.restaurant_id = a.restaurant_id
                                 and oi.order_id = a.order_id and oi.id = a.order_item_id
                           where pd.tender_seq = 1
                      ) i
                    %s
                     group by 1
                     order by %s
                    """.formatted(dimension.groupExpression(), categoryJoins, dimension.orderExpression());
        }
        return PAID + REFUNDS + """
                select %s                                                      as label,
                       count(*) filter (where pd.tender_seq = 1)               as paid_order_count,
                       0::bigint                                               as quantity,
                       coalesce(sum(pd.gross_centavos) filter (where pd.tender_seq = 1), 0) as gross_centavos,
                       coalesce(sum(pd.merchant_discount_centavos) filter (where pd.tender_seq = 1), 0)
                           + coalesce(sum(pd.discount_centavos) filter (where pd.tender_seq = 1), 0)
                                                                               as discount_centavos,
                       coalesce(sum(pd.payable_centavos) filter (where pd.tender_seq = 1), 0)
                           - coalesce(sum(rf.refunded_centavos), 0)            as net_centavos
                  from paid pd
                  left join refunds rf on rf.payment_id = pd.payment_id
                 group by 1
                 order by %s
                """.formatted(dimension.groupExpression(), dimension.orderExpression());
    }

    /** The window's money as the reconciliation header states it. */
    record Collected(long collectedCentavos, long refundedCentavos, long refundPendingCentavos) {
    }
}
