package ph.quickdish.api.offline;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The refusals of offline operation, each with the stable problem code a client branches on. A refusal that
 * applies to one command of a batch is reported inside the batch's own answer instead, with its
 * {@link OfflineConflictCode}, so a night of offline sales never fails on a single lapsed promotion.
 */
final class OfflineRules {

    private OfflineRules() {
    }

    /** A command of another restaurant, and an unknown id, look exactly alike. */
    static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
    }

    /** The terminal priced against a snapshot this server never issued. */
    static ApiProblemException snapshotUnknown() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This terminal's stored menu was not issued by this restaurant. Reconnect and load it again.",
                "snapshot-unknown");
    }

    /** It was issued, but the catalog has moved since, so what the terminal priced may no longer be true. */
    static ApiProblemException snapshotRetired() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This terminal's stored menu is out of date. Load it again before syncing.", "snapshot-retired");
    }

    /**
     * A batch that cannot mean anything: an act with no id, one that names no catalog version, or a payload of a
     * shape its kind cannot carry. It is a {@code 400} with the status's own slug, because the fault is the
     * request's shape rather than a rule of the counter.
     */
    static ApiProblemException commandInvalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message);
    }

    /** A batch bigger than one sync may carry. The terminal sends it in parts. */
    static ApiProblemException batchTooLarge() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "Too many queued acts in one sync. Send them in smaller batches.", "offline-batch-too-large");
    }
}
