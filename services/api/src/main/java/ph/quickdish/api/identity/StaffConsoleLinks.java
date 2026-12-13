package ph.quickdish.api.identity;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.net.URLEncoder;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Builds the staff-console addresses an invitation and a password-reset mail point at:
 * {@code <QUICKDISH_STAFF_BASE_URL>/invite?code=<slug>&token=<token>} and
 * {@code .../reset-password?code=<slug>&token=<token>}.
 *
 * <p>The origin is configuration and is checked once at start-up, with the same rules the customer base URL uses:
 * it must be {@code https} (plain {@code http} only for a local development host) and carry no credentials, query
 * or fragment. It is deliberately never derived from the request's {@code Host} or {@code X-Forwarded-Host}: a
 * caller who could choose the host could put a phishing link in a mail the restaurant's own staff trust.
 */
@Component
public class StaffConsoleLinks {

    private static final String ENV_NAME = "QUICKDISH_STAFF_BASE_URL";
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private final String baseUrl;

    public StaffConsoleLinks(@Value("${quickdish.staff-base-url:}") String configuredBaseUrl) {
        this.baseUrl = validate(configuredBaseUrl);
    }

    /** Where an invited person sets their first password. */
    public String inviteUrl(String restaurantSlug, String token) {
        return link("/invite", restaurantSlug, token);
    }

    /** Where a member chooses a new password. */
    public String passwordResetUrl(String restaurantSlug, String token) {
        return link("/reset-password", restaurantSlug, token);
    }

    private String link(String path, String restaurantSlug, String token) {
        return baseUrl + path + "?code=" + encode(restaurantSlug) + "&token=" + encode(token);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String validate(String configured) {
        String problem = ENV_NAME + " must be an https URL such as https://app.example.com "
                + "(http is allowed only for localhost), without credentials, query or fragment";
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException(ENV_NAME + " is required. " + problem);
        }
        URI uri;
        try {
            uri = new URI(configured.strip());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(problem);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean schemeOk = scheme.equals("https") || (scheme.equals("http") && LOCAL_HOSTS.contains(host));
        if (!schemeOk || host.isEmpty() || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new IllegalStateException(problem);
        }
        String normalized = configured.strip();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }
}
