package ph.quickdish.api.diningtable;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Builds the customer-facing address a table's QR code points to: {@code <CUSTOMER_BASE_URL>/t/<scene>}. The base
 * is checked once at startup so a QR code can never be printed for a wrong or unsafe origin: it must be {@code https}
 * (plain {@code http} only for local development hosts), and carry no credentials, query or fragment.
 */
@Component
public class CustomerLinks {

    private static final String ENV_NAME = "CUSTOMER_BASE_URL";
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private final String baseUrl;

    public CustomerLinks(@Value("${quickdish.customer-base-url:}") String configuredBaseUrl) {
        this.baseUrl = validate(configuredBaseUrl);
    }

    /** The URL a QR code for this scene token encodes. It contains no restaurant or table identifier. */
    public String sceneUrl(String scene) {
        return baseUrl + "/t/" + scene;
    }

    /**
     * Where the payment provider sends a customer after hosted checkout: the order's return page. It names the order by
     * its public id only. It carries no order token (the customer's browser already holds that), and the {@code outcome}
     * is a hint for the page's wording: it never proves a payment, only a verified webhook does.
     */
    public String orderReturnUrl(UUID orderPublicId, boolean cancelled) {
        return baseUrl + "/order/" + orderPublicId + "/return?outcome=" + (cancelled ? "cancelled" : "success");
    }

    /**
     * Where the payment provider sends a diner after paying one share of a tab. It names the share only, carries no
     * tab token (the browser already holds that in its cookie), and the {@code outcome} is a hint for the page's
     * wording: it never proves a payment, only a verified webhook does.
     */
    public String tabShareReturnUrl(UUID shareId, boolean cancelled) {
        return baseUrl + "/tab/share/" + shareId + "/return?outcome=" + (cancelled ? "cancelled" : "success");
    }

    private static String validate(String configured) {
        String problem = ENV_NAME + " must be an https URL such as https://order.example.com "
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
