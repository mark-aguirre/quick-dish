package ph.quickdish.api.catalog;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The business limits of the catalog and the text rules shared by every field. They are also stated in the
 * request annotations and in the database constraints; this class is what the service layer enforces, with
 * client-readable messages (RFC 9457 {@code detail}) that never repeat the rejected value.
 */
final class CatalogRules {
    static final int CATEGORY_NAME_MAX = 80;
    static final int PRODUCT_NAME_MAX = 120;
    static final int MODIFIER_NAME_MAX = 80;
    static final int DESCRIPTION_MAX = 1000;
    static final int POSITION_MAX = 10_000;
    /** Largest price or price delta: PHP 1,000,000.00 in centavos. */
    static final long MAX_CENTAVOS = 100_000_000L;
    static final int MAX_GROUPS_PER_PRODUCT = 20;
    static final int MAX_OPTIONS_PER_GROUP = 50;
    static final int MAX_PAGE_SIZE = 100;
    static final int DEFAULT_PAGE_SIZE = 50;

    private CatalogRules() {
    }

    /** Trims a required name and rejects blank, over-long and control-character values. */
    static String name(String raw, String field, int max) {
        String name = raw == null ? "" : raw.strip();
        if (name.isEmpty() || name.length() > max || name.chars().anyMatch(Character::isISOControl)) {
            throw invalid("%s must be 1-%d characters without control characters.".formatted(field, max));
        }
        return name;
    }

    /** Trims an optional description; blank becomes null. Line feeds are allowed, other control characters are not. */
    static String description(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.strip();
        if (text.length() > DESCRIPTION_MAX
                || text.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n')) {
            throw invalid("description must be at most %d characters without control characters."
                    .formatted(DESCRIPTION_MAX));
        }
        return text;
    }

    static ApiProblemException invalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message);
    }

    static ApiProblemException notFound(String what) {
        return new ApiProblemException(HttpStatus.NOT_FOUND, what + " not found.");
    }

    static ApiProblemException conflict(String message) {
        return new ApiProblemException(HttpStatus.CONFLICT, message);
    }
}