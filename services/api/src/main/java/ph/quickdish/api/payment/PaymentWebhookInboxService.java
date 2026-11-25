package ph.quickdish.api.payment;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.payment.PayMongoSignatureVerifier.VerificationResult;
import ph.quickdish.api.payment.WebhookCandidateLocator.Candidate;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;
import ph.quickdish.api.tenant.WebhookSigningSecret;
import tools.jackson.databind.JsonNode;

/**
 * Receives a PayMongo webhook: proves it came from PayMongo, then stores the one kind of event that pays an order in
 * the durable inbox, before the caller answers 200. It never releases an order itself; {@link PaymentWebhookWorker}
 * does that later, once, from the stored row.
 *
 * <p>Order of work, so that nothing in the request is trusted before it is proven:
 * <ol>
 *   <li>Read the body as JSON and take only the checkout session id from it. That id is untrusted; it is used to
 *       look up one candidate payment for this endpoint's environment ({@link WebhookCandidateLocator}), and through it
 *       the restaurant whose signing secret to verify with. Nothing is stored, changed or logged from the payload
 *       during this step.</li>
 *   <li>Verify {@code Paymongo-Signature} over the exact raw bytes with that restaurant's secret for this
 *       endpoint's environment ({@link PayMongoSignatureVerifier}: test endpoint reads only {@code te}, live only
 *       {@code li}, timestamp within five minutes, constant-time compare).</li>
 *   <li>Only now act on the request. An endpoint whose environment is not the deployment's active payment
 *       environment ({@link PaymentProperties#environment()}) is acknowledged as ignored and nothing is stored: a
 *       test-mode event must never release an order in a live deployment, nor the other way round. Then read the
 *       event. A {@code livemode} flag that disagrees with the endpoint, or any type other than
 *       {@code checkout_session.payment.paid}, is acknowledged and ignored. A paid event is stored (unique per
 *       restaurant and event id) and acknowledged.</li>
 * </ol>
 * Every failure before verification looks the same to the sender: one {@code 401} that says nothing about whether the
 * session, the restaurant or the secret exists. Failures are logged by reason code only.
 */
@Service
class PaymentWebhookInboxService {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentWebhookInboxService.class);
    private static final String REJECTED_DETAIL = "The webhook could not be verified.";

    /** What happened to a verified event; the label is the one word returned to PayMongo. */
    enum Receipt {
        /** A paid event was stored for processing. */
        ACCEPTED("accepted"),
        /** A paid event that was already stored (a repeat or a concurrent delivery). */
        DUPLICATE("duplicate"),
        /** A verified event this service does not act on. */
        IGNORED("ignored");

        private final String label;

        Receipt(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    private final WebhookCandidateLocator locator;
    private final PaymentCredentialService credentials;
    private final PayMongoSignatureVerifier verifier;
    private final WebhookInboxStore store;
    private final PaymentProperties properties;
    private final Clock clock;

    PaymentWebhookInboxService(WebhookCandidateLocator locator, PaymentCredentialService credentials,
            PayMongoSignatureVerifier verifier, WebhookInboxStore store, PaymentProperties properties, Clock clock) {
        this.locator = locator;
        this.credentials = credentials;
        this.verifier = verifier;
        this.store = store;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @param environment the endpoint that received the request ({@code /test} or {@code /live}); decides which
     *        stored credential set and which signature field apply
     * @param rawBody the request body exactly as received
     * @param signatureHeader the {@code Paymongo-Signature} header, or null
     * @throws ApiProblemException {@code 401} when the request cannot be verified, for whatever reason
     */
    @Transactional
    public Receipt receive(PaymentEnvironment environment, byte[] rawBody, String signatureHeader) {
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(rawBody, "rawBody");
        JsonNode root = PayMongoEvent.parse(rawBody).orElseThrow(() -> rejected(environment, "UNREADABLE_BODY"));
        String sessionId = PayMongoEvent.sessionIdOf(root).orElseThrow(() -> rejected(environment, "NO_SESSION"));
        Candidate candidate = locator.find(environment, sessionId)
                .orElseThrow(() -> rejected(environment, "NO_CANDIDATE"));
        WebhookSigningSecret secret = credentials
                .findWebhookSigningSecret(candidate.tenant().value(), environment)
                .orElseThrow(() -> rejected(environment, "NO_SECRET"));

        VerificationResult verdict = verifier.verify(rawBody, signatureHeader, secret.secret(), environment,
                clock.instant());
        if (!verdict.valid()) {
            // Nothing from the request is logged, not even the restaurant the candidate lookup found.
            throw rejected(environment, verdict.failure().name());
        }

        if (environment != properties.environment()) {
            // Verified, but for the environment this deployment does not take payments in. Acknowledge so PayMongo
            // stops retrying; store nothing. The answer and the log say nothing about the active environment or tenant.
            LOG.warn("Webhook ignored: the endpoint environment is not accepted by this deployment environment={}",
                    environment);
            return Receipt.IGNORED;
        }
        PayMongoEvent event = PayMongoEvent.from(root);
        if (event.livemode() == null || event.livemode() != (environment == PaymentEnvironment.LIVE)) {
            LOG.warn("Webhook ignored: its livemode flag does not match the endpoint environment={}", environment);
            return Receipt.IGNORED;
        }
        if (!PayMongoEvent.PAID_TYPE.equals(event.type())) {
            LOG.debug("Webhook ignored: event type is not acted on environment={}", environment);
            return Receipt.IGNORED;
        }
        if (event.eventId() == null || !sessionId.equals(event.sessionId())) {
            // Signed by PayMongo but not usable: no event id to deduplicate on, or an inconsistent session.
            LOG.warn("Webhook ignored: a verified paid event could not be used environment={}", environment);
            return Receipt.IGNORED;
        }
        boolean stored = store.insertIfNew(candidate.tenant().value(), candidate.paymentId(), environment, event,
                sha256(rawBody), clock.instant());
        LOG.info("Webhook {} environment={} restaurantId={} eventId={}", stored ? "stored" : "repeat", environment,
                candidate.tenant().value(), event.eventId());
        return stored ? Receipt.ACCEPTED : Receipt.DUPLICATE;
    }

    private static ApiProblemException rejected(PaymentEnvironment environment, String reason) {
        if ("SIGNATURE_MISMATCH".equals(reason) || "TIMESTAMP_OUT_OF_RANGE".equals(reason)) {
            LOG.warn("Webhook rejected environment={} reason={}", environment, reason);
        } else {
            LOG.debug("Webhook rejected environment={} reason={}", environment, reason);
        }
        return new ApiProblemException(HttpStatus.UNAUTHORIZED, REJECTED_DETAIL);
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
