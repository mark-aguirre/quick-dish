package ph.quickdish.api.payment;

import java.time.Instant;
import java.time.OffsetDateTime;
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

    /** The settled payment of one order, or empty when the order was never paid. */
    @Transactional(readOnly = true)
    public Optional<PaidPayment> paidPayment(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return jdbc.sql("""
                select p.payment_method, p.paid_at, p.provider_payment_id
                  from payments p
                 where p.restaurant_id = :tenant and p.order_id = :orderId
                   and %s
                """.formatted(PAID_PREDICATE))
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> new PaidPayment(rs.getString("payment_method"),
                        rs.getObject("paid_at", OffsetDateTime.class).toInstant(),
                        ProviderIds.mask(rs.getString("provider_payment_id"))))
                .optional();
    }

    /**
     * One order's settled payment.
     *
     * @param method the canonical method name the paid event carried, or null when it named none
     * @param settledAt when the payment was confirmed, which a paid row always has
     * @param maskedProviderId the provider's own reference, masked, or null when the paid event carried none
     */
    public record PaidPayment(String method, Instant settledAt, String maskedProviderId) {

        public PaidPayment {
            Objects.requireNonNull(settledAt, "settledAt");
        }
    }
}
