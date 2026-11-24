package ph.quickdish.api.payment;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A hosted checkout session as the provider created it. A value of this type always passed validation: the session
 * id looks like a PayMongo checkout session and the checkout URL is HTTPS on exactly the approved checkout host, with
 * no credentials or port override, so a hostile or faulty provider answer can neither be stored nor sent to a
 * customer's browser.
 *
 * @param providerSessionId the provider's id for the session ({@code cs_...})
 * @param checkoutUrl where to send the customer. It may carry a fragment the provider treats as a key: do not log it
 * @param expiresAt when the session stops working, or null when the provider does not say (PayMongo sessions do not
 *        expire on their own)
 */
public record HostedCheckoutSession(String providerSessionId, String checkoutUrl, Instant expiresAt) {

    /** The only host a checkout URL may point to. */
    static final String APPROVED_HOST = "checkout.paymongo.com";

    private static final Pattern SESSION_ID = Pattern.compile("cs_[A-Za-z0-9_]{8,100}");
    private static final int MAX_URL_LENGTH = 2048;

    /**
     * @throws IllegalArgumentException when the id or URL is not acceptable; the message never repeats either
     */
    public HostedCheckoutSession {
        if (providerSessionId == null || !SESSION_ID.matcher(providerSessionId).matches()) {
            throw new IllegalArgumentException("The provider session id is not a checkout session id");
        }
        if (!isApprovedCheckoutUrl(checkoutUrl)) {
            throw new IllegalArgumentException("The checkout URL is not an https URL on the approved checkout host");
        }
    }

    /** True for an {@code https} URL on exactly {@value #APPROVED_HOST}, with no user info and no non-default port. */
    static boolean isApprovedCheckoutUrl(String url) {
        if (url == null || url.isEmpty() || url.length() > MAX_URL_LENGTH
                || url.chars().anyMatch(c -> c <= 0x20 || c >= 0x7F)) {
            return false;
        }
        try {
            URI uri = new URI(url);
            return uri.getScheme() != null && uri.getScheme().toLowerCase(Locale.ROOT).equals("https")
                    && uri.getHost() != null && uri.getHost().equalsIgnoreCase(APPROVED_HOST)
                    && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443);
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /** Omits the URL: its fragment is a key to the hosted page. */
    @Override
    public String toString() {
        return "HostedCheckoutSession[providerSessionId=%s]".formatted(providerSessionId);
    }
}
