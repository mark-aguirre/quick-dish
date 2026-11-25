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

    public PaymentProperties {
        if (environment == null) {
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
     */
    public record PayMongo(
            @DefaultValue("https://api.paymongo.com") String baseUrl,
            @DefaultValue("3s") Duration connectTimeout,
            @DefaultValue("10s") Duration readTimeout) {


        public PayMongo {
            baseUrl = validateBaseUrl(baseUrl);
            requirePositive(connectTimeout, "quickdish.payment.paymongo.connect-timeout");
            requirePositive(readTimeout, "quickdish.payment.paymongo.read-timeout");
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
     */
    public record Fake(String checkoutBaseUrl) {
        private static final String PROBLEM = "quickdish.payment.fake.checkout-base-url must be an https URL, or an "
                + "http URL on localhost, 127.0.0.1 or [::1], with no credentials, query or fragment";

        public Fake {
            checkoutBaseUrl = checkoutBaseUrl == null || checkoutBaseUrl.isBlank() ? null : validate(checkoutBaseUrl);
        }

        /** No fake checkout page configured. */
        public static Fake none() {
            return new Fake(null);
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
