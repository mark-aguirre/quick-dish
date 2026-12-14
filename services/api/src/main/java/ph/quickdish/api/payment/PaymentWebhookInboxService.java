package ph.quickdish.api.payment;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
 * Receives a PayMongo webhook: proves it came from PayMongo, then stores the kinds of event this service acts on —
 * the one that pays an order and the two that settle a refund — in the durable inbox, before the caller answers 200.
 * It never releases an order or settles a refund itself; {@link PaymentWebhookWorker} does that later, once, from the
 * stored row.
 *
 * <p>Order of work, so that nothing in the request is trusted before it is proven:
 * <ol>
 *   <li>Read the body as JSON and take only one identifier from it: the checkout session id, or, for a refund event
 *       (which names no session), the refund's payment id and failing that the refund's own id. That identifier is
 *       untrusted; it is used to look up one candidate payment for this endpoint's environment
 *       ({@link WebhookCandidateLocator}), and through it the restaurant whose signing secret to verify with.
 *       Nothing is stored, changed or logged from the payload during this step.</li>
 *   <li>Verify {@code Paymongo-Signature} over the exact raw bytes with that restaurant's secret for this
 *       endpoint's environment ({@link PayMongoSignatureVerifier}: test endpoint reads only {@code te}, live only
 *       {@code li}, timestamp within five minutes, constant-time compare).</li>
 *   <li>Only now act on the request. An endpoint whose environment is not the deployment's active payment
 *       environment ({@link PaymentProperties#environment()}) is acknowledged as ignored and nothing is stored: a
 *       test-mode event must never release an order in a live deployment, nor the other way round. Then read the
 *       event. A {@code livemode} flag that disagrees with the endpoint, or any type other than
 *       {@code checkout_session.payment.paid}, {@code payment.refunded} and {@code payment.refund.updated}, is
 *       acknowledged and ignored, as is a signed body whose own identifier disagrees with the one the candidate
 *       lookup was made with. An event of those three types is stored (unique per restaurant and event id) and
 *       acknowledged.</li>
 * </ol>
 * Every failure before verification looks the same to the sender: one {@code 401} that says nothing about whether the
 * session, the restaurant or the secret exists. Failures are logged by reason code only.
 */
@Service
class PaymentWebhookInboxService {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentWebhookInboxService.class);
    private static final String REJECTED_DETAIL = "The webhook could not be verified.";
    private static final String PROVIDER = "PAYMONGO";

    /** The three event types this service stores; every other verified type is acknowledged and ignored. */
    private static final Set<String> ACTED_ON = Set.of(PayMongoEvent.PAID_TYPE, PayMongoEvent.REFUNDED_TYPE,
            PayMongoEvent.REFUND_UPDATED_TYPE);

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
        Lookup lookup = locate(environment, root);
        Candidate candidate = lookup.candidate();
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
        if (!ACTED_ON.contains(event.type())) {
            LOG.debug("Webhook ignored: event type is not acted on environment={}", environment);
            return Receipt.IGNORED;
        }
        if (event.eventId() == null || !lookup.agreesWith(event)) {
            // Signed by PayMongo but not usable: no event id to deduplicate on, or the signed body names a
            // different identifier than the one the candidate lookup was made with.
            LOG.warn("Webhook ignored: a verified event could not be used environment={}", environment);
            return Receipt.IGNORED;
        }
        boolean stored = store.insertIfNew(candidate.tenant().value(), candidate.paymentId(), environment, event,
                sha256(rawBody), clock.instant());
        LOG.info("Webhook {} environment={} eventId={}", stored ? "stored" : "repeat", environment,
                event.eventId());
        return stored ? Receipt.ACCEPTED : Receipt.DUPLICATE;
    }

    /**
     * Which identifier of the unverified body found the candidate payment, and therefore which identifier of the
     * <em>signed</em> body has to agree with it before anything is stored. Without that comparison an unverified
     * lookup key could be written beside a verified body.
     */
    private record Lookup(Candidate candidate, Key key, String value) {

        private enum Key { SESSION, REFUND_PAYMENT, REFUND }

        boolean agreesWith(PayMongoEvent event) {
            return switch (key) {
                case SESSION -> value.equals(event.sessionId());
                case REFUND_PAYMENT -> value.equals(event.refundPaymentId());
                case REFUND -> value.equals(event.refundId());
            };
        }
    }

    /**
     * Finds the candidate payment from the unverified body: by its checkout session, or, for a body that names no
     * session, by the payment its refund belongs to, and failing that by a refund this service already knows.
     * Nothing is stored, changed or logged from the payload here, and every failure is the same {@code 401}.
     */
    private Lookup locate(PaymentEnvironment environment, JsonNode root) {
        Optional<String> sessionId = PayMongoEvent.sessionIdOf(root);
        if (sessionId.isPresent()) {
            return locator.find(environment, sessionId.get())
                    .map(candidate -> new Lookup(candidate, Lookup.Key.SESSION, sessionId.get()))
                    .orElseThrow(() -> rejected(environment, "NO_CANDIDATE"));
        }
        Optional<String> refundPaymentId = PayMongoEvent.refundPaymentIdOf(root);
        if (refundPaymentId.isPresent()) {
            Optional<Candidate> byPayment =
                    locator.findByProviderPaymentId(PROVIDER, environment, refundPaymentId.get());
            if (byPayment.isPresent()) {
                return new Lookup(byPayment.get(), Lookup.Key.REFUND_PAYMENT, refundPaymentId.get());
            }
        }
        String refundId = PayMongoEvent.refundIdOf(root)
                .orElseThrow(() -> rejected(environment, "NO_SESSION"));
        return locator.findByProviderRefundId(PROVIDER, environment, refundId)
                .map(candidate -> new Lookup(candidate, Lookup.Key.REFUND, refundId))
                .orElseThrow(() -> rejected(environment, "NO_CANDIDATE"));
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
