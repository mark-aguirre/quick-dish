package ph.quickdish.api.payment;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Reads the tenders of one bill. A subject may carry several since {@code V42} narrowed the two live-state unique
 * indexes, so "the payment of this order" became "the payments of this order", and this is the one place the
 * application asks for all of them.
 *
 * <p>It is hand-written SQL rather than a repository read because a tender names the member who took it, which
 * lives in another feature's table, and because {@code tendered_centavos}, {@code change_centavos} and
 * {@code client_request_id} are columns the {@code Payment} entity deliberately does not map: they describe money
 * in a drawer, not a provider session. Every statement is scoped by restaurant id in its first predicate and reads
 * the {@code payments_order_allocations_idx} and {@code payments_share_allocations_idx} indexes {@code V42} added.
 */
@Component
class AllocationQuery {

    /**
     * One tender against a bill, as the settlement view and the receipt's tender block print it.
     *
     * @param amountCentavos how much of the bill this tender settles, which for a cash tender is not what was
     *        handed over
     * @param changeCentavos what went back, computed against this allocation alone; null for a provider tender
     * @param collectedByName the member who took the cash, by the name the console shows; null when the provider
     *        settled it with nobody at a counter
     */
    record Tender(UUID paymentId, PaymentStatus status, String method, long amountCentavos,
            Long tenderedCentavos, Long changeCentavos, UUID collectedBy, String collectedByName,
            Instant createdAt, Instant paidAt) {
    }

    /** A hosted checkout one allocation already opened, which is what a repeated request key is answered from. */
    record Started(UUID paymentId, UUID orderId, UUID tabShareId, long amountCentavos, PaymentStatus status,
            String provider, String checkoutUrl, Instant checkoutExpiresAt) {
    }

    private static final String TENDERS = """
            select p.id, p.status, p.payment_method, p.amount_centavos, p.tendered_centavos, p.change_centavos,
                   p.collected_by, u.display_name as collected_by_name, p.created_at, p.paid_at
              from payments p
              left join staff_users u on u.restaurant_id = p.restaurant_id and u.id = p.collected_by
             where p.restaurant_id = :tenant and p.%s = :subjectId
             order by p.created_at, p.id
            """;

    private final JdbcClient jdbc;

    AllocationQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Every tender against one order, oldest first, including those that failed or expired. */
    @Transactional(readOnly = true)
    List<Tender> forOrder(TenantId tenant, UUID orderId) {
        return tenders(tenant, "order_id", orderId);
    }

    /** Every tender against one share of a tab, oldest first. */
    @Transactional(readOnly = true)
    List<Tender> forShare(TenantId tenant, UUID tabShareId) {
        return tenders(tenant, "tab_share_id", tabShareId);
    }

    private List<Tender> tenders(TenantId tenant, String subjectColumn, UUID subjectId) {
        return jdbc.sql(TENDERS.formatted(subjectColumn))
                .param("tenant", tenant.value())
                .param("subjectId", subjectId)
                .query((rs, row) -> new Tender(rs.getObject("id", UUID.class),
                        PaymentStatus.valueOf(rs.getString("status")), rs.getString("payment_method"),
                        rs.getLong("amount_centavos"), (Long) rs.getObject("tendered_centavos"),
                        (Long) rs.getObject("change_centavos"), rs.getObject("collected_by", UUID.class),
                        rs.getString("collected_by_name"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(), instant(rs, "paid_at")))
                .list();
    }

    /**
     * The allocation this request key already started, if any. It is read before anything else an allocation does,
     * so a double-tapped Confirm answers with the session or the tender it already produced rather than reaching
     * the live-state unique index, which would read as "somebody else is already settling this".
     */
    @Transactional(readOnly = true)
    Optional<Started> byRequestKey(TenantId tenant, UUID clientRequestId) {
        return jdbc.sql("""
                select id, order_id, tab_share_id, amount_centavos, status, provider, checkout_url,
                       checkout_expires_at
                  from payments
                 where restaurant_id = :tenant and client_request_id = :clientRequestId
                """)
                .param("tenant", tenant.value())
                .param("clientRequestId", clientRequestId)
                .query((rs, row) -> new Started(rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class), rs.getObject("tab_share_id", UUID.class),
                        rs.getLong("amount_centavos"), PaymentStatus.valueOf(rs.getString("status")),
                        rs.getString("provider"), rs.getString("checkout_url"),
                        instant(rs, "checkout_expires_at")))
                .optional();
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
