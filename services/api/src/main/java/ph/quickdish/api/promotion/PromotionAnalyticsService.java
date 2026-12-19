package ph.quickdish.api.promotion;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.promotion.PromotionViews.PromotionAnalyticsProductView;
import ph.quickdish.api.promotion.PromotionViews.PromotionAnalyticsRevisionView;
import ph.quickdish.api.promotion.PromotionViews.PromotionAnalyticsTableView;
import ph.quickdish.api.promotion.PromotionViews.PromotionAnalyticsTotalsView;
import ph.quickdish.api.promotion.PromotionViews.PromotionAnalyticsView;

/**
 * What one campaign is attributable to: the paid orders that carried it and the amounts those orders really
 * reconciled to. It is a read side only; it stores nothing and changes no counter.
 *
 * <p>Every figure comes from rows that are already immutable. An order qualifies when its promotion redemption
 * settled - the reservation reached {@code REDEEMED}, which happens when the order was paid or was released with
 * nothing to pay - so a live 30-minute hold, an unpaid checkout and an expired hold are all invisible here. The
 * amounts are then read from the order's frozen calculation snapshot, which is the calculation the diner was
 * charged against, and the campaign's own share of the merchant discount comes from its immutable order promotion
 * application. A later edit, pause, archive or schedule change therefore cannot move a reported figure.
 *
 * <p>The reported totals are attributable, not causal. They say what the orders carrying this campaign were worth;
 * they do not claim the campaign produced that sale, and nothing here reports uplift, a redemption rate against
 * impressions, or any new-versus-returning diner figure, because QuickDish has neither impression data nor a
 * durable customer identity.
 */
@Service
@PreAuthorize("hasAuthority('PERM_PROMOTION_READ')")
public class PromotionAnalyticsService {

    /** How many products the breakdown names. The merchant needs the leaders, not every line ever sold. */
    private static final int TOP_PRODUCTS = 20;

    /**
     * The paid orders of one campaign in one date window, with the amounts each of them froze.
     *
     * <p>One row per order: an order can carry a campaign at most once ({@code
     * order_promotion_applications_promotion_key}) and holds capacity for it at most once ({@code
     * promotion_reservations_order_promotion_key}). The statutory layer stays separate from the merchant layer, so
     * the stored identity {@code payable = gross - merchant_discount - vat_exempt - discount} reconciles across
     * every total below.
     *
     * <p>A redemption a refund later reversed is still attributed, because this report answers what the deal
     * sold. Dropping a reversed order would make a merchant watch history shrink with no explanation; netting
     * refunds off revenue is the sales report's question, and the refund rows carry every component it needs.
     */
    private static final String ATTRIBUTED = """
            with attributed as (
                select r.order_id,
                       r.revision_number,
                       r.application_id,
                       a.discount_centavos as promotion_discount_centavos,
                       o.table_id,
                       o.table_label,
                       o.created_at as ordered_at,
                       c.gross_centavos,
                       c.merchant_discount_centavos,
                       c.post_promotion_gross_centavos,
                       c.vat_exempt_centavos + c.discount_centavos as statutory_discount_centavos,
                       c.payable_centavos
                  from promotion_reservations r
                  join order_promotion_applications a
                    on a.restaurant_id = r.restaurant_id and a.order_id = r.order_id and a.id = r.application_id
                  join orders o
                    on o.restaurant_id = r.restaurant_id and o.id = r.order_id
                  join calculation_snapshots c
                    on c.restaurant_id = o.restaurant_id and c.id = o.frozen_calculation_snapshot_id
                 where r.restaurant_id = :tenant
                   and r.promotion_id = :promotionId
                   and r.state in ('REDEEMED', 'REVERSED')
                   and (cast(:from as timestamptz) is null or r.settled_at >= cast(:from as timestamptz))
                   and (cast(:until as timestamptz) is null or r.settled_at < cast(:until as timestamptz))
            )
            """;

    private static final String TOTALS = ATTRIBUTED + """
            select count(*) as paid_orders,
                   coalesce(sum(gross_centavos), 0) as catalog_gross_centavos,
                   coalesce(sum(promotion_discount_centavos), 0) as promotion_discount_centavos,
                   coalesce(sum(merchant_discount_centavos), 0) as merchant_discount_centavos,
                   coalesce(sum(post_promotion_gross_centavos), 0) as sales_after_promotion_centavos,
                   coalesce(sum(statutory_discount_centavos), 0) as statutory_discount_centavos,
                   coalesce(sum(payable_centavos), 0) as paid_sales_centavos
              from attributed
            """;

    private static final String REVISIONS = ATTRIBUTED + """
            select t.revision_number,
                   v.name,
                   v.published_at,
                   count(*) as paid_orders,
                   sum(t.promotion_discount_centavos) as promotion_discount_centavos,
                   sum(t.payable_centavos) as paid_sales_centavos
              from attributed t
              join promotion_revisions v
                on v.restaurant_id = :tenant and v.promotion_id = :promotionId
               and v.revision_number = t.revision_number
             group by t.revision_number, v.name, v.published_at
             order by t.revision_number
            """;

    /**
     * What was sold in those orders, per product, and what this campaign took off those lines. Every line of an
     * attributed order counts, including a line a reward added, because a free item is still an item that left the
     * kitchen. The discount column is this campaign's own allocation, so a line another promotion discounted adds
     * nothing to it. A renamed product keeps one row, named as the newest order stored it.
     */
    private static final String PRODUCTS = ATTRIBUTED + """
            , item_discounts as (
                select d.order_id,
                       d.order_item_id,
                       sum(d.discount_centavos) as discount_centavos
                  from order_promotion_adjustments d
                  join attributed t on t.order_id = d.order_id and t.application_id = d.application_id
                 where d.restaurant_id = :tenant
                 group by d.order_id, d.order_item_id
            )
            select i.product_id,
                   (array_agg(i.product_name order by i.created_at desc, i.id desc))[1] as product_name,
                   sum(i.quantity) as quantity,
                   coalesce(sum(x.discount_centavos), 0) as promotion_discount_centavos
              from attributed t
              join order_items i on i.restaurant_id = :tenant and i.order_id = t.order_id
              left join item_discounts x on x.order_id = i.order_id and x.order_item_id = i.id
             group by i.product_id
             order by quantity desc, promotion_discount_centavos desc, product_name asc, i.product_id asc
             limit :limit
            """;

    private static final String TABLES = ATTRIBUTED + """
            select t.table_id,
                   (array_agg(t.table_label order by t.ordered_at desc, t.order_id desc))[1] as table_label,
                   count(*) as paid_orders,
                   sum(t.promotion_discount_centavos) as promotion_discount_centavos,
                   sum(t.payable_centavos) as paid_sales_centavos
              from attributed t
             group by t.table_id
             order by paid_orders desc, paid_sales_centavos desc, table_label asc, t.table_id asc
            """;

    private final JdbcClient jdbc;

    PromotionAnalyticsService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One campaign's attributable performance for the signed-in restaurant. A campaign of another restaurant and
     * an unknown campaign get the same not found answer.
     *
     * @param from the first local day to include, inclusive, or null for every day since the campaign began
     * @param to the last local day to include, inclusive, or null for every day up to now; both are read in
     *        {@code Asia/Manila}, so a window is whole restaurant days rather than UTC days
     */
    @Transactional(readOnly = true)
    public PromotionAnalyticsView analytics(UUID promotionId, LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "from must not be after to.");
        }
        UUID tenant = CurrentStaff.current().restaurantId().value();
        String name = jdbc.sql("select name from promotions where restaurant_id = :tenant and id = :promotionId")
                .param("tenant", tenant)
                .param("promotionId", promotionId)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "Promotion not found."));
        Map<String, Object> window = window(tenant, promotionId, from, to);

        PromotionAnalyticsTotalsView totals = jdbc.sql(TOTALS).params(window)
                .query((rs, row) -> totals(rs.getLong("paid_orders"), rs.getLong("catalog_gross_centavos"),
                        rs.getLong("promotion_discount_centavos"), rs.getLong("merchant_discount_centavos"),
                        rs.getLong("sales_after_promotion_centavos"), rs.getLong("statutory_discount_centavos"),
                        rs.getLong("paid_sales_centavos")))
                .single();
        List<PromotionAnalyticsRevisionView> revisions = jdbc.sql(REVISIONS).params(window)
                .query((rs, row) -> new PromotionAnalyticsRevisionView(rs.getInt("revision_number"),
                        rs.getString("name"), instant(rs, "published_at"), rs.getLong("paid_orders"),
                        rs.getLong("promotion_discount_centavos"), rs.getLong("paid_sales_centavos")))
                .list();
        Map<String, Object> productWindow = new HashMap<>(window);
        productWindow.put("limit", TOP_PRODUCTS);
        List<PromotionAnalyticsProductView> products = jdbc.sql(PRODUCTS).params(productWindow)
                .query((rs, row) -> new PromotionAnalyticsProductView(rs.getObject("product_id", UUID.class),
                        rs.getString("product_name"), rs.getLong("quantity"),
                        rs.getLong("promotion_discount_centavos")))
                .list();
        List<PromotionAnalyticsTableView> tables = jdbc.sql(TABLES).params(window)
                .query((rs, row) -> new PromotionAnalyticsTableView(rs.getObject("table_id", UUID.class),
                        rs.getString("table_label"), rs.getLong("paid_orders"),
                        rs.getLong("promotion_discount_centavos"), rs.getLong("paid_sales_centavos")))
                .list();
        return new PromotionAnalyticsView(promotionId, name, from, to, totals, revisions, products, tables);
    }

    /** The campaign, the restaurant and the half-open instant window the local days name. */
    private static Map<String, Object> window(UUID tenant, UUID promotionId, LocalDate from, LocalDate to) {
        Map<String, Object> params = new HashMap<>();
        params.put("tenant", tenant);
        params.put("promotionId", promotionId);
        params.put("from", from == null ? null : from.atStartOfDay(PromotionDefinition.MANILA).toOffsetDateTime());
        params.put("until",
                to == null ? null : to.plusDays(1).atStartOfDay(PromotionDefinition.MANILA).toOffsetDateTime());
        return params;
    }

    /**
     * The average of whole centavos, rounded half up, because every amount QuickDish reports is a whole centavo.
     * An average of no orders is zero rather than an error.
     */
    private static PromotionAnalyticsTotalsView totals(long paidOrders, long catalogGross, long promotionDiscount,
            long merchantDiscount, long salesAfterPromotion, long statutoryDiscount, long paidSales) {
        long average = paidOrders == 0 ? 0L
                : BigDecimal.valueOf(paidSales)
                        .divide(BigDecimal.valueOf(paidOrders), 0, RoundingMode.HALF_UP)
                        .longValueExact();
        return new PromotionAnalyticsTotalsView(paidOrders, catalogGross, promotionDiscount, merchantDiscount,
                salesAfterPromotion, statutoryDiscount, paidSales, average);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
