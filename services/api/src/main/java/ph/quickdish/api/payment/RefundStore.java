package ph.quickdish.api.payment;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * The statements a refund needs beside its own row: the payment's two refund counters, the refund chain of one
 * payment, and the lines a refund takes off a ticket.
 *
 * <p>Every method runs inside the caller's transaction, which {@link Propagation#MANDATORY} enforces, and every
 * counter move is made while the caller holds the payment's row lock. The counters are also proved against the
 * refunds behind them by a deferred constraint trigger when that transaction commits, so a move that disagrees
 * with the rows it was written beside cannot be committed at all.
 *
 * <p>Every statement is scoped by restaurant id, and no filter value is ever concatenated into the SQL.
 */
@Component
class RefundStore {

    /** The payment's money as the refund gates read it, under the payment's own lock. */
    record Counters(long amountCentavos, long refundedCentavos, long refundPendingCentavos) {

        /** What is still refundable, counting this product's own refunds only. */
        long refundableCentavos() {
            return amountCentavos - refundedCentavos - refundPendingCentavos;
        }
    }

    /** One line of the order as it was sold, which is what a refund's own lines are computed from. */
    record SoldLine(UUID orderItemId, String productName, int quantity, long lineTotalCentavos) {
    }

    /**
     * The order's service charge as it was charged, and what its earlier refunds already gave back of it. A
     * {@code FAILED} refund is excluded, exactly as it is from the payment's own counters: money that never left
     * is not money returned.
     */
    record ServiceChargeState(long chargedCentavos, long refundedCentavos) {

        /** What is still to go back, which the next refund takes its share of. */
        long remainingCentavos() {
            return Math.subtractExact(chargedCentavos, refundedCentavos);
        }
    }

    /** One line a refund takes back, already priced by the per-line rule. */
    record RefundLine(UUID orderItemId, int quantity, long grossCentavos, long amountCentavos) {
    }

    /**
     * A refund the safety net has taken responsibility for, with everything a listing and a resend need. There is
     * no {@code toString}: it carries the provider's identifiers.
     */
    record Due(UUID refundId, TenantId tenant, UUID paymentId, RefundStatus status, long amountCentavos,
            int attemptCount, String providerRefundId, String providerReason, PaymentEnvironment environment,
            String providerPaymentId, String paymentMethod, String orderNumber) {
    }

    /** One refund of the same payment, as the listing matcher needs to see it. */
    record Sibling(UUID refundId, String providerRefundId, long amountCentavos) {
    }

    /** How the refunds in flight stand, as one pass sees them. */
    record Backlog(long pending, long stuck, long failed, long owed) {
    }

    private final JdbcClient jdbc;

    RefundStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The payment's amount and its two refund counters. */
    @Transactional(propagation = Propagation.MANDATORY)
    Counters counters(TenantId tenant, UUID paymentId) {
        return jdbc.sql("""
                select amount_centavos, refunded_centavos, refund_pending_centavos
                  from payments
                 where restaurant_id = :tenant and id = :paymentId
                """)
                .param("tenant", tenant.value())
                .param("paymentId", paymentId)
                .query((rs, row) -> new Counters(rs.getLong("amount_centavos"), rs.getLong("refunded_centavos"),
                        rs.getLong("refund_pending_centavos")))
                .single();
    }

    /** One share's charged service charge and what its earlier refunds returned of it. */
    @Transactional(propagation = Propagation.MANDATORY)
    ServiceChargeState shareServiceCharge(TenantId tenant, UUID shareId) {
        return jdbc.sql("""
                select s.service_charge_centavos as charged_centavos,
                       coalesce((select sum(r.service_charge_centavos)
                                   from order_refunds r
                                  where r.restaurant_id = s.restaurant_id and r.tab_share_id = s.id
                                    and r.status <> 'FAILED'), 0) as refunded_centavos
                  from tab_shares s
                 where s.restaurant_id = :tenant and s.id = :shareId
                """)
                .param("tenant", tenant.value())
                .param("shareId", shareId)
                .query((rs, row) -> new ServiceChargeState(rs.getLong("charged_centavos"),
                        rs.getLong("refunded_centavos")))
                .single();
    }

    /**
     * How many money actions this restaurant has taken since {@code since}, counting both trails. A share refund
     * is recorded in the tab's trail rather than an order's, so a cap that read only one of them would let a
     * restaurant take twice as many.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    long moneyActionsSince(TenantId tenant, Instant since) {
        return jdbc.sql("""
                select (select count(*) from order_staff_actions
                         where restaurant_id = :tenant and created_at >= :since)
                     + (select count(*) from tab_staff_actions
                         where restaurant_id = :tenant and created_at >= :since)
                """)
                .param("tenant", tenant.value())
                .param("since", utc(since))
                .query(Long.class)
                .single();
    }

    /** The order's charged service charge and what its earlier refunds returned of it. */
    @Transactional(propagation = Propagation.MANDATORY)
    ServiceChargeState serviceCharge(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select o.service_charge_centavos as charged_centavos,
                       coalesce((select sum(r.service_charge_centavos)
                                   from order_refunds r
                                  where r.restaurant_id = o.restaurant_id and r.order_id = o.id
                                    and r.status <> 'FAILED'), 0) as refunded_centavos
                  from orders o
                 where o.restaurant_id = :tenant and o.id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> new ServiceChargeState(rs.getLong("charged_centavos"),
                        rs.getLong("refunded_centavos")))
                .single();
    }

    /** A refund was committed: its amount is now on its way back and is counted as pending. */
    @Transactional(propagation = Propagation.MANDATORY)
    void addPending(TenantId tenant, UUID paymentId, long amountCentavos, Instant now) {
        move(tenant, paymentId, 0, amountCentavos, now);
    }

    /** The money landed: it stops being pending and becomes refunded. */
    @Transactional(propagation = Propagation.MANDATORY)
    void settlePending(TenantId tenant, UUID paymentId, long amountCentavos, Instant now) {
        move(tenant, paymentId, amountCentavos, -amountCentavos, now);
    }

    /** The refund failed: it moved no money, so the pending total gives its amount back. */
    @Transactional(propagation = Propagation.MANDATORY)
    void releasePending(TenantId tenant, UUID paymentId, long amountCentavos, Instant now) {
        move(tenant, paymentId, 0, -amountCentavos, now);
    }

    /** A void moved no money and was settled on the spot, so only the refunded total records it. */
    @Transactional(propagation = Propagation.MANDATORY)
    void recordVoid(TenantId tenant, UUID paymentId, Instant now) {
        move(tenant, paymentId, 0, 0, now);
    }

    /**
     * Cash left the drawer inside this transaction, so its amount becomes refunded at once and is never pending:
     * there is no provider to wait for, and {@code refund_pending_centavos} counts what is on its way back.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void recordCashRefund(TenantId tenant, UUID paymentId, long amountCentavos, Instant now) {
        move(tenant, paymentId, amountCentavos, 0, now);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private void move(TenantId tenant, UUID paymentId, long refundedDelta, long pendingDelta, Instant now) {
        int updated = jdbc.sql("""
                update payments
                   set refunded_centavos = refunded_centavos + :refundedDelta,
                       refund_pending_centavos = refund_pending_centavos + :pendingDelta,
                       updated_at = :now
                 where restaurant_id = :tenant and id = :paymentId
                """)
                .param("refundedDelta", refundedDelta)
                .param("pendingDelta", pendingDelta)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .param("tenant", tenant.value())
                .param("paymentId", paymentId)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("The payment a refund belongs to could not be updated");
        }
    }

    /**
     * Notes that this payment was refunded outside the product, which closes it to further refunds here. Both
     * reconciliation columns are written, because the database requires them to agree, and the note overwrites an
     * earlier one: a refund made in the provider's dashboard is the more actionable fact, and the notes it can
     * overwrite are only ever about a payment that had not been paid yet.
     *
     * <p>The counters are deliberately not moved: they are a function of this product's own refunds, and the
     * deferred trigger would refuse a counter that disagrees with the rows behind it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void noteExternalRefund(TenantId tenant, UUID paymentId, String code, Instant now) {
        int updated = jdbc.sql("""
                update payments
                   set reconciliation_code = :code, reconciled_at = :now, updated_at = :now
                 where restaurant_id = :tenant and id = :paymentId
                """)
                .param("code", code)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .param("tenant", tenant.value())
                .param("paymentId", paymentId)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("The payment a refund belongs to could not be noted");
        }
    }

    /**
     * The chain head: the resulting snapshot of the newest refund of this payment that is not failed, which is
     * what the next refund's remainder is computed from. A failed refund moved no money, so it leaves the chain.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    Optional<UUID> chainHeadSnapshotId(TenantId tenant, UUID paymentId) {
        return jdbc.sql("""
                select resulting_snapshot_id
                  from order_refunds
                 where restaurant_id = :tenant and payment_id = :paymentId and status <> 'FAILED'
                 order by created_at desc, id desc
                 limit 1
                """)
                .param("tenant", tenant.value())
                .param("paymentId", paymentId)
                .query(UUID.class)
                .optional();
    }

    /**
     * The mode this order is established in: the kind of the newest refund of this payment that is not failed and
     * is not a full refund. A full refund establishes nothing, and a failed attempt establishes nothing either, so
     * a restaurant whose first line refund was rejected can still refund an amount.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    Optional<RefundMode> establishedMode(TenantId tenant, UUID paymentId) {
        return jdbc.sql("""
                select kind
                  from order_refunds
                 where restaurant_id = :tenant and payment_id = :paymentId and status <> 'FAILED'
                   and kind in ('AMOUNT', 'LINES')
                 order by created_at desc, id desc
                 limit 1
                """)
                .param("tenant", tenant.value())
                .param("paymentId", paymentId)
                .query(String.class)
                .optional()
                .map(RefundMode::valueOf);
    }

    /** True while another refund of this payment is still waiting, which the provider refuses to run alongside. */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean hasWaitingRefund(TenantId tenant, UUID paymentId) {
        return jdbc.sql("""
                select count(*)
                  from order_refunds
                 where restaurant_id = :tenant and payment_id = :paymentId
                   and status in ('REQUESTED', 'PENDING')
                """)
                .param("tenant", tenant.value())
                .param("paymentId", paymentId)
                .query(Long.class).single() > 0;
    }

    /** The order's lines as they were sold, in the order the diner chose them. */
    @Transactional(propagation = Propagation.MANDATORY)
    List<SoldLine> soldLines(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select id, product_name, quantity, line_total_centavos
                  from order_items
                 where restaurant_id = :tenant and order_id = :orderId
                 order by position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> new SoldLine(rs.getObject("id", UUID.class), rs.getString("product_name"),
                        rs.getInt("quantity"), rs.getLong("line_total_centavos")))
                .list();
    }

    /**
     * The refunds the safety net may act on now, locked and skipping the ones another pass holds: requested
     * refunds whose next attempt is due, and refunds the provider accepted that have waited past their stale
     * window — four days for one carrying a claim link, because the diner has three of them to use it.
     *
     * <p>It reads across restaurants because the pass serves all of them, and every row it goes on to write is
     * addressed by its own restaurant id and id. The caller leases what it takes and commits before doing any
     * network work, so a crash leaves the rows free again rather than held.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    List<Due> dueRefunds(Instant now, Instant pendingCutoff, Instant claimLinkCutoff, int batchSize) {
        return jdbc.sql("""
                select r.id, r.restaurant_id, r.payment_id, r.status, r.amount_centavos, r.attempt_count,
                       r.provider_refund_id, r.provider_reason, r.environment, p.provider_payment_id,
                       p.payment_method, o.order_number
                  from order_refunds r
                  join payments p on p.restaurant_id = r.restaurant_id and p.id = r.payment_id
                  join orders o on o.restaurant_id = r.restaurant_id and o.id = r.order_id
                 where (r.lease_expires_at is null or r.lease_expires_at < :now)
                   and ((r.status = 'REQUESTED' and r.next_attempt_at <= :now)
                        or (r.status = 'PENDING'
                            and (r.next_attempt_at is null or r.next_attempt_at <= :now)
                            and r.requested_at < case when r.provider_transfer_link is null
                                                      then :pendingCutoff else :claimLinkCutoff end))
                 order by r.next_attempt_at, r.requested_at, r.id
                 limit :batch
                   for update of r skip locked
                """)
                .param("now", utc(now))
                .param("pendingCutoff", utc(pendingCutoff))
                .param("claimLinkCutoff", utc(claimLinkCutoff))
                .param("batch", batchSize)
                .query((rs, row) -> new Due(
                        rs.getObject("id", UUID.class),
                        new TenantId(rs.getObject("restaurant_id", UUID.class)),
                        rs.getObject("payment_id", UUID.class),
                        RefundStatus.valueOf(rs.getString("status")),
                        rs.getLong("amount_centavos"),
                        rs.getInt("attempt_count"),
                        rs.getString("provider_refund_id"),
                        rs.getString("provider_reason"),
                        PaymentEnvironment.parse(rs.getString("environment")),
                        rs.getString("provider_payment_id"),
                        rs.getString("payment_method"),
                        rs.getString("order_number")))
                .list();
    }

    /** Takes responsibility for one refund until {@code leaseUntil}; the caller holds its row lock. */
    @Transactional(propagation = Propagation.MANDATORY)
    void lease(TenantId tenant, UUID refundId, Instant leaseUntil, Instant now) {
        jdbc.sql("""
                update order_refunds
                   set lease_expires_at = :leaseUntil, updated_at = :now
                 where restaurant_id = :tenant and id = :refundId
                """)
                .param("leaseUntil", utc(leaseUntil))
                .param("now", utc(now))
                .param("tenant", tenant.value())
                .param("refundId", refundId)
                .update();
    }

    /**
     * Every refund of one payment, which is what a listing is matched against: an entry the provider holds is ours
     * when it names one of these, and an amount alone decides only when exactly one of them is unaccounted for.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    List<Sibling> refundsOfPayment(TenantId tenant, UUID paymentId) {
        return jdbc.sql("""
                select id, provider_refund_id, amount_centavos
                  from order_refunds
                 where restaurant_id = :tenant and payment_id = :paymentId
                 order by created_at, id
                """)
                .param("tenant", tenant.value())
                .param("paymentId", paymentId)
                .query((rs, row) -> new Sibling(rs.getObject("id", UUID.class),
                        rs.getString("provider_refund_id"), rs.getLong("amount_centavos")))
                .list();
    }

    /**
     * The four numbers the safety net gauges: refunds still waiting, those past their stale window, those kept as
     * failed, and the money legs a provider rule left open — a cancelled order whose payment still has a refundable
     * amount and nothing on its way back.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    Backlog backlog(Instant staleCutoff) {
        return jdbc.sql("""
                select (select count(*) from order_refunds
                         where status in ('REQUESTED', 'PENDING')) pending,
                       (select count(*) from order_refunds
                         where status in ('REQUESTED', 'PENDING') and requested_at < :staleCutoff) stuck,
                       (select count(*) from order_refunds where status = 'FAILED') failed,
                       (select count(*)
                          from payments p
                          join orders o on o.restaurant_id = p.restaurant_id and o.id = p.order_id
                         where o.status = 'CANCELLED' and p.status = 'PAID'
                           and p.amount_centavos - p.refunded_centavos - p.refund_pending_centavos > 0
                           and not exists (select 1 from order_refunds r
                                            where r.restaurant_id = p.restaurant_id and r.payment_id = p.id
                                              and r.status in ('REQUESTED', 'PENDING'))) owed
                """)
                .param("staleCutoff", utc(staleCutoff))
                .query((rs, row) -> new Backlog(rs.getLong("pending"), rs.getLong("stuck"), rs.getLong("failed"),
                        rs.getLong("owed")))
                .single();
    }

    /** Writes the units one refund took back. The rows are immutable by database trigger once written. */
    @Transactional(propagation = Propagation.MANDATORY)
    void insertLines(TenantId tenant, UUID orderId, UUID refundId, List<RefundLine> lines, Instant now) {
        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        for (RefundLine line : lines) {
            jdbc.sql("""
                    insert into order_refund_lines (id, restaurant_id, order_id, refund_id, order_item_id, quantity,
                            gross_centavos, amount_centavos, created_at)
                    values (:id, :tenant, :orderId, :refundId, :orderItemId, :quantity, :gross, :amount, :now)
                    """)
                    .param("id", UUID.randomUUID())
                    .param("tenant", tenant.value())
                    .param("orderId", orderId)
                    .param("refundId", refundId)
                    .param("orderItemId", line.orderItemId())
                    .param("quantity", line.quantity())
                    .param("gross", line.grossCentavos())
                    .param("amount", line.amountCentavos())
                    .param("now", at)
                    .update();
        }
    }
}
