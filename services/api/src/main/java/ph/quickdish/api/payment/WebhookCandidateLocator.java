package ph.quickdish.api.payment;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Finds which payment (and therefore which restaurant) an <em>unverified</em> webhook claims to be about, so the right
 * restaurant's signing secret can be used to check it. This is the one lookup in the payment feature that is not
 * already scoped by a restaurant, because the restaurant is exactly what is being looked for.
 *
 * <p>It is deliberately narrow:
 * <ul>
 *   <li>the key is the provider's checkout session id together with the endpoint's environment and the PayMongo
 *       provider; the table's unique key {@code (provider, environment, provider_session_id)} makes the answer
 *       a single payment or none. A refund event carries no checkout session, so it is looked up by the provider's
 *       payment id and, failing that, by the provider's refund id, each single-valued by a unique key of its
 *       own;</li>
 *   <li>it returns two identifiers and nothing else: no amount, status, URL or secret;</li>
 *   <li>nothing found, or any other payment, gives the same empty answer, so a caller cannot tell a session that
 *       does not exist from one that belongs to another environment;</li>
 *   <li>the answer is a candidate only. The caller must verify the signature with that restaurant's secret before it
 *       stores, changes or logs anything that came from the request.</li>
 * </ul>
 */
@Component
class WebhookCandidateLocator {

    private final JdbcClient jdbc;

    WebhookCandidateLocator(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The payment a webhook claims to be about; not yet trusted. */
    record Candidate(TenantId tenant, UUID paymentId) {
    }

    Optional<Candidate> find(PaymentEnvironment environment, String providerSessionId) {
        return jdbc.sql("select restaurant_id, id from payments where provider = 'PAYMONGO' "
                        + "and environment = :environment and provider_session_id = :sessionId")
                .param("environment", environment.name())
                .param("sessionId", providerSessionId)
                .query((rs, row) -> new Candidate(new TenantId(rs.getObject("restaurant_id", UUID.class)),
                        rs.getObject("id", UUID.class)))
                .optional();
    }

    /**
     * The payment a refund webhook claims to be about, by the provider's own payment id. A refund event names no
     * checkout session, so this is the key it has instead. It takes the provider because the fake gateway writes
     * its own payment ids into the same column, and because the unique key it relies on
     * ({@code payments_provider_payment_key}) is single-valued only with the provider and environment in hand.
     */
    Optional<Candidate> findByProviderPaymentId(String provider, PaymentEnvironment environment,
            String providerPaymentId) {
        return jdbc.sql("select restaurant_id, id from payments where provider = :provider "
                        + "and environment = :environment and provider_payment_id = :providerPaymentId")
                .param("provider", provider)
                .param("environment", environment.name())
                .param("providerPaymentId", providerPaymentId)
                .query((rs, row) -> new Candidate(new TenantId(rs.getObject("restaurant_id", UUID.class)),
                        rs.getObject("id", UUID.class)))
                .optional();
    }

    /**
     * The payment behind a refund this service already knows, by the provider's own refund id: the second try for a
     * body that names only the refund. Single-valued by {@code order_refunds_provider_refund_key}, which is why the
     * provider and the environment are part of the key here too, and it returns the same two identifiers as the
     * others and nothing of the refund itself.
     */
    Optional<Candidate> findByProviderRefundId(String provider, PaymentEnvironment environment,
            String providerRefundId) {
        return jdbc.sql("select restaurant_id, payment_id from order_refunds where provider = :provider "
                        + "and environment = :environment and provider_refund_id = :providerRefundId")
                .param("provider", provider)
                .param("environment", environment.name())
                .param("providerRefundId", providerRefundId)
                .query((rs, row) -> new Candidate(new TenantId(rs.getObject("restaurant_id", UUID.class)),
                        rs.getObject("payment_id", UUID.class)))
                .optional();
    }
}
