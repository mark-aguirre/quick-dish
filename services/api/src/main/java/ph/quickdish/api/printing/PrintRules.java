package ph.quickdish.api.printing;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The refusals of printing, each with the stable problem code a client branches on. No message names a device, a
 * document's contents or anything of another restaurant.
 */
final class PrintRules {

    private PrintRules() {
    }

    /** A job of another restaurant, and an unknown id, look exactly alike. */
    static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
    }

    /** The job already printed, so there is nothing left to report or to send again. */
    static ApiProblemException jobSettled() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This document has already printed.", "print-job-settled");
    }

    /** A failure with no code, or a success carrying one: the two have to agree. */
    static ApiProblemException resultInvalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message, "print-result-invalid");
    }

    /** The request key already queued something else, so it cannot answer for this. */
    static ApiProblemException requestKeyReused() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This request key was already used for a different document.", "request-key-reused");
    }
}
