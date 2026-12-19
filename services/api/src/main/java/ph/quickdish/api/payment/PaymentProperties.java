package ph.quickdish.api.payment;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Payment settings ({@code quickdish.payment.*}), validated when the application starts so a missing or unsafe
 * value stops the boot instead of failing the first checkout. Messages name the property, never its value.
 *
 * @param environment which stored credential set checkouts use, {@code TEST} or {@code LIVE}. Required: there is no
 *        default, so a deployment can never charge real money (or silently run in test mode) by omission
 * @param paymongo how the PayMongo API is reached
 * @param reservation how concurrent callers of one order's checkout share the single provider call
 * @param fake settings of the fake gateway; read only when {@code quickdish.payment.gateway=fake}, which exists only
 *        under the {@code test} or {@code local-e2e} profile
 */
@ConfigurationProperties("quickdish.payment")
public record PaymentProperties(
        PaymentEnvironment environment,
        @DefaultValue PayMongo paymongo,
        @DefaultValue Reservation reservation,
        @DefaultValue Fake fake) {

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    /** The refunds collection as the two PayMongo pages that show a complete working request write it. */
    static final String DEFAULT_REFUND_URL = "https://api.paymongo.com/v1/refunds";

    /** The refunds collection of the one rail PayMongo documents on a host of its own. */
    static final String DEFAULT_QRPH_REFUND_URL = "https://refunds-api.paymongo.com/v1/refunds";

    /** The fake gateway's three refund outcomes, which decide what a refund asked of it answers. */
    static final Set<String> FAKE_REFUND_OUTCOMES = Set.of("succeeded", "pending", "rejected");

    public PaymentProperties {
        // NONE is cash, which belongs to no credential set and is never something a deployment can be configured
        // to charge with: refusing it here is what keeps "the active environment" meaning TEST or LIVE.
        if (environment == null || environment == PaymentEnvironment.NONE) {
            throw new IllegalArgumentException("quickdish.payment.environment is required and must be TEST or LIVE");
        }
        Objects.requireNonNull(paymongo, "paymongo");
        Objects.requireNonNull(reservation, "reservation");
        Objects.requireNonNull(fake, "fake");
        if (reservation.lease().compareTo(paymongo.connectTimeout().plus(paymongo.readTimeout())) <= 0) {
            throw new IllegalArgumentException("quickdish.payment.reservation.lease must be longer than the "
                    + "PayMongo connect and read timeouts together, or a second caller could call PayMongo while "
                    + "the first is still waiting for it");
        }
    }

    /**
     * @param baseUrl the PayMongo API origin; {@code https} (plain {@code http} only for a loopback host, so tests can
     *        stub the provider), without credentials, path, query or fragment. The merchant's secret key is sent
     *        here, so nothing else is accepted
     * @param connectTimeout how long to wait for a connection
     * @param readTimeout how long to wait for PayMongo's answer
     * @param refundUrl the refunds collection, which PayMongo's own pages write three different ways, so the path is
     *        configuration rather than code. A refund is created with {@code POST} here, the refunds of one payment
     *        are listed with {@code GET} here, and one refund is read at {@code {refundUrl}/{id}}, so settling this
     *        one value settles all three calls
     * @param qrphRefundUrl the refunds collection of the one rail PayMongo documents on a different host; used only
     *        when the payment's method is that rail
     */
    public record PayMongo(
            @DefaultValue("https://api.paymongo.com") String baseUrl,
            @DefaultValue("3s") Duration connectTimeout,
            @DefaultValue("10s") Duration readTimeout,
            @DefaultValue(DEFAULT_REFUND_URL) String refundUrl,
            @DefaultValue(DEFAULT_QRPH_REFUND_URL) String qrphRefundUrl) {


        public PayMongo {
            baseUrl = validateBaseUrl(baseUrl);
            requirePositive(connectTimeout, "quickdish.payment.paymongo.connect-timeout");
            requirePositive(readTimeout, "quickdish.payment.paymongo.read-timeout");
            refundUrl = validateRefundUrl(refundUrl, "quickdish.payment.paymongo.refund-url");
            qrphRefundUrl = validateRefundUrl(qrphRefundUrl, "quickdish.payment.paymongo.qrph-refund-url");
        }

        /** The documented refund URLs, for a caller that configures only the API origin and the two timeouts. */
        public static PayMongo of(String baseUrl, Duration connectTimeout, Duration readTimeout) {
            return new PayMongo(baseUrl, connectTimeout, readTimeout, DEFAULT_REFUND_URL, DEFAULT_QRPH_REFUND_URL);
        }

        private static String validateBaseUrl(String configured) {
            String problem = "quickdish.payment.paymongo.base-url must be an https origin such as "
                    + "https://api.paymongo.com (http only for localhost), with no credentials, path, query or fragment";
            if (configured == null || configured.isBlank()) {
                throw new IllegalArgumentException(problem);
            }
            URI uri;
            try {
                uri = new URI(configured.strip());
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException(problem);
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean schemeOk = scheme.equals("https") || (scheme.equals("http") && LOOPBACK.contains(host));
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            if (!schemeOk || host.isEmpty() || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !(path.isEmpty() || path.equals("/"))) {
                throw new IllegalArgumentException(problem);
            }
            return configured.strip().replaceAll("/+$", "");
        }

        /**
         * A refund URL is a complete {@code https} URL with a path, not an origin: PayMongo publishes the refunds
         * collection on two hosts and under two paths. Plain {@code http} is accepted on a loopback host only, for
         * the same reason the API origin accepts it: so a test can stub the provider.
         */
        private static String validateRefundUrl(String configured, String property) {
            String problem = property + " must be an absolute https URL with a path, such as "
                    + DEFAULT_REFUND_URL + " (http only for localhost), with no credentials, query or fragment";
            if (configured == null || configured.isBlank()) {
                throw new IllegalArgumentException(problem);
            }
            URI uri;
            try {
                uri = new URI(configured.strip());
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException(problem);
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean schemeOk = scheme.equals("https") || (scheme.equals("http") && LOOPBACK.contains(host));
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            if (!schemeOk || host.isEmpty() || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || path.length() < 2
                    || configured.chars().anyMatch(character -> character <= 0x20 || character >= 0x7F)) {
                throw new IllegalArgumentException(problem);
            }
            return configured.strip().replaceAll("/+$", "");
        }
    }

    /**
     * Before calling PayMongo, one caller reserves the order's payment for {@code lease}. Other callers of the same
     * order wait (polling every {@code pollInterval}, for at most {@code maxWait}) for the session instead of
     * calling PayMongo again. The lease must outlast the provider call: connect plus read timeout.
     *
     * @param lease how long a reservation holds before another caller may take over
     * @param pollInterval how often a waiting caller looks again
     * @param maxWait the longest a caller waits before answering "try again"
     */
    public record Reservation(
            @DefaultValue("30s") Duration lease,
            @DefaultValue("150ms") Duration pollInterval,
            @DefaultValue("15s") Duration maxWait) {

        public Reservation {
            requirePositive(lease, "quickdish.payment.reservation.lease");
            requirePositive(pollInterval, "quickdish.payment.reservation.poll-interval");
            requirePositive(maxWait, "quickdish.payment.reservation.max-wait");
        }

        /** The production defaults. */
        public static Reservation defaults() {
            return new Reservation(Duration.ofSeconds(30), Duration.ofMillis(150), Duration.ofSeconds(15));
        }
    }

    /**
     * Where the fake gateway sends the customer: {@code ${checkoutBaseUrl}/{sessionId}}, so a local page can play the
     * hosted checkout. This never affects PayMongo, whose checkout host is fixed.
     *
     * @param checkoutBaseUrl the origin (and optional path) of the local checkout page, for example
     *        {@code http://localhost:3000/fake-checkout}. {@code https}, or plain {@code http} only for a loopback host,
     *        without credentials, query or fragment. Absent unless set; the fake gateway refuses to start without it
     * @param refundOutcome what a refund asked of the fake answers: {@code succeeded} (the default),
     *        {@code pending} (so the waiting state and its claim link can be exercised) or {@code rejected}
     * @param refundClaimLink whether a fake refund also returns a claim link, which is how the one rail that makes
     *        the diner claim the money is exercised without the provider
     */
    public record Fake(String checkoutBaseUrl, String refundOutcome, Boolean refundClaimLink) {
        private static final String PROBLEM = "quickdish.payment.fake.checkout-base-url must be an https URL, or an "
                + "http URL on localhost, 127.0.0.1 or [::1], with no credentials, query or fragment";

        public Fake {
            checkoutBaseUrl = checkoutBaseUrl == null || checkoutBaseUrl.isBlank() ? null : validate(checkoutBaseUrl);
            refundOutcome = refundOutcome == null || refundOutcome.isBlank() ? "succeeded"
                    : refundOutcome.strip().toLowerCase(Locale.ROOT);
            if (!FAKE_REFUND_OUTCOMES.contains(refundOutcome)) {
                throw new IllegalArgumentException("quickdish.payment.fake.refund-outcome must be one of "
                        + FAKE_REFUND_OUTCOMES);
            }
            refundClaimLink = refundClaimLink != null && refundClaimLink;
        }

        /** No fake checkout page configured. */
        public static Fake none() {
            return new Fake(null, null, false);
        }

        /** A fake checkout page whose refunds succeed at once and return no claim link. */
        public static Fake of(String checkoutBaseUrl) {
            return new Fake(checkoutBaseUrl, null, false);
        }

        private static String validate(String configured) {
            URI uri;
            try {
                uri = new URI(configured.strip());
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException(PROBLEM);
            }
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean schemeOk = scheme.equals("https") || (scheme.equals("http") && LOOPBACK.contains(host));
            if (!schemeOk || host.isEmpty() || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || configured.chars().anyMatch(c -> c <= 0x20 || c >= 0x7F)) {
                throw new IllegalArgumentException(PROBLEM);
            }
            return configured.strip().replaceAll("/+$", "");
        }
    }

    private static void requirePositive(Duration value, String property) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(property + " must be a positive duration");
        }
    }
}
