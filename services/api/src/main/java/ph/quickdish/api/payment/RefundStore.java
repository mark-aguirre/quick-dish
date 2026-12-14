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

    /** One line a refund takes back, already priced by the per-line rule. */
    record RefundLine(UUID orderItemId, int quantity, long grossCentavos, long amountCentavos) {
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
