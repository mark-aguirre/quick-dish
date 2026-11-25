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
 *       a single payment or none;</li>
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
}
