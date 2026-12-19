package ph.quickdish.api.diningtable;

import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.common.web.ServiceUnavailableException;

/**
 * The business limits of dining tables. They are also stated in the request annotations and in the database
 * constraints; this class is what the service layer enforces, with client-readable messages that never repeat the
 * rejected value.
 */
final class TableRules {

    static final int LABEL_MAX = 40;
    static final int MAX_PAGE_SIZE = 100;
    static final int DEFAULT_PAGE_SIZE = 50;
    private static final long SERVICE_POINT_RETRY_AFTER_SECONDS = 60;
    /** A token may be set to expire at most this long from now; longer is almost certainly a typing error. */
    static final Duration MAX_TOKEN_LIFETIME = Duration.ofDays(730);

    private TableRules() {
    }

    /** Trims the label and rejects blank, over-long and control-character values. */
    static String label(String raw) {
        String label = raw == null ? "" : raw.strip();
        if (label.isEmpty() || label.length() > LABEL_MAX || label.chars().anyMatch(Character::isISOControl)) {
            throw invalid("label must be 1-%d characters without control characters.".formatted(LABEL_MAX));
        }
        return label;
    }

    /** An optional expiry must lie in the future and within {@link #MAX_TOKEN_LIFETIME}. */
    static Instant expiry(Instant requested, Instant now) {
        if (requested == null) {
            return null;
        }
        if (!requested.isAfter(now) || requested.isAfter(now.plus(MAX_TOKEN_LIFETIME))) {
            throw invalid("tokenExpiresAt must be in the future and within %d days.".formatted(
                    MAX_TOKEN_LIFETIME.toDays()));
        }
        return requested;
    }

    /** The file name of a QR download: lowercase letters, digits and hyphens only, so no header can be injected. */
    static String fileName(String label) {
        String slug = label.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        return (slug.isEmpty() ? "table" : slug.length() > 40 ? slug.substring(0, 40) : slug) + "-qr.svg";
    }

    static ApiProblemException invalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message);
    }

    static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "Table not found.");
    }

    static ApiProblemException conflict(String message) {
        return new ApiProblemException(HttpStatus.CONFLICT, message);
    }

    /**
     * The counter service point a takeout sale is sold at could not be labelled, because the restaurant has named
     * its own tables after the counter. An operator's case rather than a staff member's, so the detail names what
     * an administrator has to change.
     */
    static ServiceUnavailableException servicePointUnavailable() {
        return new ServiceUnavailableException(
                "Takeout cannot be sold right now. Ask an administrator to rename the tables named after the "
                        + "counter.", SERVICE_POINT_RETRY_AFTER_SECONDS, "staff-unavailable");
    }
}
