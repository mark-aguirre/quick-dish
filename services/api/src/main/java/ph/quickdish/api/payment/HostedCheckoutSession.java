package ph.quickdish.api.payment;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A hosted checkout session as the provider created it. A value of this type always passed validation for its
 * provider, so a hostile or faulty provider answer can neither be stored nor sent to a customer's browser:
 * <ul>
 *   <li>{@code PAYMONGO} (the only provider in production): the checkout URL is HTTPS on exactly
 *       {@value #APPROVED_HOST}, with no credentials or port override. This rule is fixed, not configurable, and never
 *       admits a loopback or plain-HTTP address.</li>
 *   <li>{@code FAKE} (test and local end-to-end runs only): the URL is HTTPS, or plain HTTP only for a loopback host,
 *       with no credentials, so a local page can stand in for the hosted checkout.</li>
 * </ul>
 * The 3-argument constructor always means PayMongo; only {@link FakePaymentGateway} creates a {@code FAKE} session.
 * The database repeats the same per-provider rule (migration V7), so a row cannot hold a URL its provider would not
 * have produced.
 *
 * @param providerSessionId the provider's id for the session ({@code cs_...})
 * @param checkoutUrl where to send the customer. It may carry a fragment the provider treats as a key: do not log it
 * @param expiresAt when the session stops working, or null when the provider does not say (PayMongo sessions do not
 *        expire on their own)
 * @param provider which provider's rule the URL was checked against: {@code PAYMONGO} or {@code FAKE}
 */
public record HostedCheckoutSession(String providerSessionId, String checkoutUrl, Instant expiresAt, String provider) {

    /** The only host a PayMongo checkout URL may point to. */
    static final String APPROVED_HOST = "checkout.paymongo.com";

    private static final String PAYMONGO = "PAYMONGO";
    private static final String FAKE = "FAKE";
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final Pattern SESSION_ID = Pattern.compile("cs_[A-Za-z0-9_]{8,100}");
    private static final int MAX_URL_LENGTH = 2048;

    /** A PayMongo session: the checkout URL must be https on exactly the approved host. */
    public HostedCheckoutSession(String providerSessionId, String checkoutUrl, Instant expiresAt) {
        this(providerSessionId, checkoutUrl, expiresAt, PAYMONGO);
    }

    /**
     * @throws IllegalArgumentException when the id or URL is not acceptable for the provider; the message never
     *         repeats either
     */
    public HostedCheckoutSession {
        if (providerSessionId == null || !SESSION_ID.matcher(providerSessionId).matches()) {
            throw new IllegalArgumentException("The provider session id is not a checkout session id");
        }
        boolean acceptable = switch (provider == null ? "" : provider) {
            case PAYMONGO -> isApprovedCheckoutUrl(checkoutUrl);
            case FAKE -> isLocalCheckoutUrl(checkoutUrl);
            default -> throw new IllegalArgumentException("The checkout provider is not known");
        };
        if (!acceptable) {
            throw new IllegalArgumentException("The checkout URL is not acceptable for the payment provider");
        }
    }

    /** True for an {@code https} URL on exactly {@value #APPROVED_HOST}, with no user info and no non-default port. */
    static boolean isApprovedCheckoutUrl(String url) {
        URI uri = parse(url);
        return uri != null && "https".equals(scheme(uri)) && uri.getHost() != null
                && uri.getHost().equalsIgnoreCase(APPROVED_HOST)
                && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443);
    }

    /**
     * True for the checkout URL of a fake provider: {@code https} on any host, or {@code http} on a loopback host
     * only; never with user info. Used for test and local end-to-end runs; PayMongo sessions never use it.
     */
    static boolean isLocalCheckoutUrl(String url) {
        URI uri = parse(url);
        if (uri == null || uri.getHost() == null || uri.getRawUserInfo() != null) {
            return false;
        }
        String scheme = scheme(uri);
        return "https".equals(scheme)
                || ("http".equals(scheme) && LOOPBACK_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT)));
    }

    private static URI parse(String url) {
        if (url == null || url.isEmpty() || url.length() > MAX_URL_LENGTH
                || url.chars().anyMatch(c -> c <= 0x20 || c >= 0x7F)) {
            return null;
        }
        try {
            return new URI(url);
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static String scheme(URI uri) {
        return uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    }

    /** Omits the URL: its fragment is a key to the hosted page. */
    @Override
    public String toString() {
        return "HostedCheckoutSession[providerSessionId=%s, provider=%s]".formatted(providerSessionId, provider);
    }
}
