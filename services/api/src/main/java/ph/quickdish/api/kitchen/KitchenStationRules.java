package ph.quickdish.api.kitchen;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The limits of a kitchen station and the failures a caller can act on. The same rules are stated in the request
 * annotations and in the database constraints; this class is what the service enforces, with client-readable
 * messages (RFC 9457 {@code detail}) that never repeat the rejected value.
 *
 * <p>Every rejected field is a {@code 400}, as {@code CatalogRules.invalid} already is; the three failures a
 * client branches on carry a problem code, which becomes the problem {@code type}.
 */
final class KitchenStationRules {
    static final int NAME_MAX = 40;
    static final int POSITION_MAX = 10_000;
    /** The most live stations one restaurant may hold. A kitchen with more than this is not being routed. */
    static final int MAX_STATIONS = 12;

    private KitchenStationRules() {
    }

    /** Trims a required name and rejects blank, over-long and control-character values. */
    static String name(String raw) {
        String name = raw == null ? "" : raw.strip();
        if (name.isEmpty() || name.length() > NAME_MAX || name.chars().anyMatch(Character::isISOControl)) {
            throw invalid("name must be 1-%d characters without control characters.".formatted(NAME_MAX));
        }
        return name;
    }

    static int position(Integer raw) {
        if (raw == null || raw < 0 || raw > POSITION_MAX) {
            throw invalid("displayPosition must be between 0 and %d.".formatted(POSITION_MAX));
        }
        return raw;
    }

    /**
     * Applies the default of an absent destination. A value outside the enum never reaches here: the request body
     * fails to bind and is already a {@code 400}. The database repeats the same three values as a check.
     */
    static StationDestination destination(StationDestination raw) {
        return raw == null ? StationDestination.KITCHEN_BOARD : raw;
    }

    static ApiProblemException invalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message);
    }

    static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.",
                "station-not-found");
    }

    static ApiProblemException nameTaken() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "Another station of this restaurant already has that name.", "station-name-taken");
    }

    static ApiProblemException limitReached() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This restaurant already has %d stations. Remove one first.".formatted(MAX_STATIONS),
                "station-limit-reached");
    }

    /**
     * The station's own board still has unfinished orders on it, so it is not removed. Completing a cook's work on
     * their behalf would decide what happened to food on the pass, which is worse than one more tap.
     */
    static ApiProblemException hasOpenTickets() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "Finish this station's open orders before removing it.", "station-has-open-tickets");
    }
}
