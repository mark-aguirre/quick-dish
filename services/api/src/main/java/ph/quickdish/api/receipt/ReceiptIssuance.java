package ph.quickdish.api.receipt;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.payment.OrderPaymentQuery;

/**
 * Issues the receipts a settled sale is still missing, for the callers that must not compute a tax figure over a
 * sale with no frozen receipt row.
 *
 * <p>There are two of them and they ask the same question. The background sweep asks it of every restaurant, so
 * no completed sale is left without a document. A Z-read asks it of one restaurant up to its cutoff, because the
 * VAT block of a register read is summed from frozen {@code receipts} rows and never recomputed: a sale whose
 * receipt has not been issued yet would be in the sales figures and in none of the tax classes.
 *
 * <p>The due query is the two-branch settled union, not the order branch alone. A tab share's receipt is issued
 * only when somebody opens it, so a settled split bill nobody looked at has no receipt and no sweep that selects
 * on {@code p.order_id} would ever issue one: it would sit in the sales and tender figures, in none of the VAT
 * classes, and in {@code unreceiptedSaleCount} on every Z-read for ever.
 *
 * <p>Each issue runs in the shipped {@code REQUIRES_NEW} path, so a number conflict between this call and a diner
 * opening their own receipt resolves exactly as two diners racing resolve today: one insert wins and the other
 * transaction, its counter increment included, rolls back. One sale that cannot be issued never stops the batch.
 */
@Service
public class ReceiptIssuance {

    private static final Logger LOG = LoggerFactory.getLogger(ReceiptIssuance.class);

    /**
     * Settled sales with no receipt, oldest payment first. The order branch excludes an order with no frozen
     * charge snapshot, because the issuer refuses one without marking it, so every pre-snapshot order would
     * occupy the batch for ever; the share branch requires the share's own frozen calculation for the same
     * reason. A restaurant filter is appended by the caller that has one.
     *
     * <p>A <em>settled</em> sale is one whose tenders have reached its amount due, which since mixed tender is not
     * the same thing as one PAID payment: a bill paid in part has a PAID tender and is still owed, and issuing its
     * receipt would freeze a document stating a total nobody has handed over. Such a bill is excluded by its open
     * settlement row, and the rows of a bill that was settled with several tenders are collapsed to one.
     */
    private static final String DUE = """
            select restaurant_id, order_id, tab_share_id, payment_method, paid_at
              from (
                select p.restaurant_id, p.order_id, null::uuid as tab_share_id, p.payment_method, p.paid_at,
                       row_number() over (partition by p.restaurant_id, p.order_id
                                          order by p.paid_at desc, p.id desc) as tender_rank
                  from payments p
                 where %1$s
                   and p.order_id is not null
                   and p.paid_at <= :paidBefore
                   %2$s
                   and exists (select 1 from orders o
                                where o.restaurant_id = p.restaurant_id and o.id = p.order_id
                                  and o.frozen_calculation_snapshot_id is not null)
                   and not exists (select 1 from subject_settlements ss
                                    where ss.restaurant_id = p.restaurant_id and ss.order_id = p.order_id
                                      and ss.status <> 'SETTLED')
                   and not exists (select 1 from receipts r
                                    where r.restaurant_id = p.restaurant_id and r.order_id = p.order_id)
                union all
                select p.restaurant_id, null::uuid as order_id, p.tab_share_id, p.payment_method, p.paid_at,
                       row_number() over (partition by p.restaurant_id, p.tab_share_id
                                          order by p.paid_at desc, p.id desc) as tender_rank
                  from payments p
                  join tab_shares s on s.restaurant_id = p.restaurant_id and s.id = p.tab_share_id
                 where %1$s
                   and p.tab_share_id is not null
                   and p.paid_at <= :paidBefore
                   %2$s
                   and s.calculation_snapshot_id is not null
                   and not exists (select 1 from subject_settlements ss
                                    where ss.restaurant_id = p.restaurant_id and ss.tab_share_id = p.tab_share_id
                                      and ss.status <> 'SETTLED')
                   and not exists (select 1 from receipts r
                                    where r.restaurant_id = p.restaurant_id and r.tab_share_id = p.tab_share_id)
              ) due
             -- One row per sale, not one per tender: a bill settled by cash and a card is two PAID payments and
             -- still one receipt, named after the tender that completed it.
             where tender_rank = 1
             order by paid_at, order_id, tab_share_id
             limit :batchSize
            """;

    private final JdbcClient jdbc;
    private final ReceiptIssuer issuer;

    ReceiptIssuance(JdbcClient jdbc, ReceiptIssuer issuer) {
        this.jdbc = jdbc;
        this.issuer = issuer;
    }

    /**
     * Issues the receipts one restaurant's sales settled before {@code until} are missing. It must be called
     * outside a transaction: each issue opens its own.
     *
     * @return how many receipts this call issued
     */
    public int issueSettledBefore(TenantId tenant, Instant until, int limit) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(until, "until");
        return issue(due(until, limit, tenant));
    }

    /**
     * The same for every restaurant, which is what the background sweep runs. It must be called outside a
     * transaction.
     *
     * @return how many receipts this pass issued
     */
    public int issueSettledBefore(Instant until, int limit) {
        Objects.requireNonNull(until, "until");
        List<SettledSale> due = due(until, limit, null);
        int issued = issue(due);
        if (!due.isEmpty()) {
            LOG.info("Receipt sweep examined={} issued={}", due.size(), issued);
        }
        return issued;
    }

    private int issue(List<SettledSale> due) {
        int issued = 0;
        for (SettledSale sale : due) {
            try {
                if (sale.orderId() != null) {
                    issuer.issue(sale.tenant(), sale.orderId(), sale.paymentMethod());
                } else {
                    issuer.issueForShare(sale.tenant(), sale.shareId(), sale.paymentMethod());
                }
                issued++;
            } catch (RuntimeException e) {
                // One sale that cannot be issued must not stop the batch: it is retried next pass, and a
                // persistent failure shows up as a warning on every pass and on every read as an unreceipted sale.
                LOG.warn("A receipt could not be issued order={} share={} errorType={}", sale.orderId(),
                        sale.shareId(), e.getClass().getSimpleName());
            }
        }
        return issued;
    }

    @Transactional(readOnly = true)
    List<SettledSale> due(Instant paidBefore, int limit, TenantId tenant) {
        String tenantFilter = tenant == null ? "" : "and p.restaurant_id = :tenant";
        JdbcClient.StatementSpec statement = jdbc
                .sql(DUE.formatted(OrderPaymentQuery.PAID_PREDICATE, tenantFilter))
                .param("paidBefore", OffsetDateTime.ofInstant(paidBefore, ZoneOffset.UTC))
                .param("batchSize", limit);
        if (tenant != null) {
            statement = statement.param("tenant", tenant.value());
        }
        return statement
                .query((rs, row) -> new SettledSale(new TenantId(rs.getObject("restaurant_id", UUID.class)),
                        rs.getObject("order_id", UUID.class), rs.getObject("tab_share_id", UUID.class),
                        rs.getString("payment_method")))
                .list();
    }

    /** One settled sale waiting for its receipt. Exactly one of the two subjects is named. */
    record SettledSale(TenantId tenant, UUID orderId, UUID shareId, String paymentMethod) {
    }
}
