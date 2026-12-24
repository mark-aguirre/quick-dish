package ph.quickdish.api.payment;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The one answer to "did money arrive for this order", and the only thing the rest of the process reads of the
 * {@code payments} table. Order status deliberately says nothing here: an abandoned checkout is driven to
 * {@code CANCELLED} without a payment, so a status-based gate would state a sale that never happened.
 *
 * <p>The provider's identifier is masked inside this feature, as it is everywhere else.
 */
@Service
public class OrderPaymentQuery {

    /**
     * The predicate every receipt path uses, written once. A reader that needs the same question answered over
     * many rows (the receipt sweep) binds this fragment rather than restating it.
     */
    public static final String PAID_PREDICATE = "p.status = 'PAID' and p.paid_at is not null";

    private final JdbcClient jdbc;

    OrderPaymentQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The settled payment of one share of a tab, or empty when that share was never paid. A tab round has no
     * payment of its own, so it never qualifies for a receipt at all; a share does, which is the whole of why the
     * receiptable question is asked of the subject rather than of the order.
     */
    @Transactional(readOnly = true)
    public Optional<PaidPayment> paidSharePayment(TenantId tenant, UUID shareId) {
        return paidTendersOfShare(tenant, shareId).stream().findFirst();
    }

    /** The settled payment of one order, or empty when the order was never paid. */
    @Transactional(readOnly = true)
    public Optional<PaidPayment> paidPayment(TenantId tenant, UUID orderId) {
        return paidTendersOfOrder(tenant, orderId).stream().findFirst();
    }

    /**
     * Every tender that settled one order, newest first. A bill may be paid with several since {@code V42}
     * narrowed the live-state unique indexes, and a receipt prints all of them; "the payment of this order" is the
     * first of this list, which on an undivided sale is the only row there has ever been.
     */
    @Transactional(readOnly = true)
    public List<PaidPayment> paidTendersOfOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return paidTenders(tenant, "order_id", orderId);
    }

    /** Every tender that settled one share of a tab, newest first. */
    @Transactional(readOnly = true)
    public List<PaidPayment> paidTendersOfShare(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        return paidTenders(tenant, "tab_share_id", shareId);
    }

    private List<PaidPayment> paidTenders(TenantId tenant, String subjectColumn, UUID subjectId) {
        return jdbc.sql("""
                select p.payment_method, p.paid_at, p.provider_payment_id, p.amount_centavos,
                       p.tendered_centavos, p.change_centavos
                  from payments p
                 where p.restaurant_id = :tenant and p.%s = :subjectId
                   and %s
                 order by p.paid_at desc, p.id desc
                """.formatted(subjectColumn, PAID_PREDICATE))
                .param("tenant", tenant.value())
                .param("subjectId", subjectId)
                .query((rs, row) -> paidPayment(rs))
                .list();
    }

    /**
     * One row of the one query that answers "did money arrive". The tender and the change are read here rather
     * than by a second query, because both receipt document builders print them from this answer.
     */
    private static PaidPayment paidPayment(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new PaidPayment(rs.getString("payment_method"),
                rs.getObject("paid_at", OffsetDateTime.class).toInstant(),
                ProviderIds.mask(rs.getString("provider_payment_id")),
                rs.getObject("tendered_centavos", Long.class),
                rs.getObject("change_centavos", Long.class),
                rs.getLong("amount_centavos"));
    }

    /**
     * One order's settled payment.
     *
     * @param method the canonical method name the paid event carried, or {@code cash} for a tender taken at the
     *        counter, or null when the provider named none
     * @param settledAt when the payment was confirmed, which a paid row always has
     * @param maskedProviderId the provider's own reference, masked, or null when the paid event carried none
     * @param tenderedCentavos what the customer handed over, for a cash payment; null for a provider payment
     * @param changeCentavos what was given back, for a cash payment; null for a provider payment. Zero is a tender
     *        with no change, which is not the same answer as null
     * @param amountCentavos how much of the bill this tender settled, which on an undivided sale is all of it
     */
    public record PaidPayment(String method, Instant settledAt, String maskedProviderId, Long tenderedCentavos,
            Long changeCentavos, long amountCentavos) {

        public PaidPayment {
            Objects.requireNonNull(settledAt, "settledAt");
        }

        /** A payment that reached a provider, which has no tender and no change of its own. */
        public PaidPayment(String method, Instant settledAt, String maskedProviderId) {
            this(method, settledAt, maskedProviderId, null, null, 0);
        }
    }
}
