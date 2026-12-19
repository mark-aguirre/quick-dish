package ph.quickdish.api.common.web;

import org.springframework.http.HttpHeaders;

/**
 * A deliberate {@code 503}: something this request depends on is temporarily unavailable and the same request may
 * succeed shortly. Unlike an unexpected failure its message is written for the caller and is returned as the RFC 9457
 * {@code detail}, and {@code Retry-After} says when to try again. The message must never contain secrets or internal
 * details.
 */
public class ServiceUnavailableException extends RuntimeException {

    private final long retryAfterSeconds;
    private final String problemCode;

    public ServiceUnavailableException(String clientMessage, long retryAfterSeconds) {
        this(clientMessage, retryAfterSeconds, null);
    }

    /**
     * @param problemCode the stable slug of this failure, or null to use the status slug. One {@code 503} with
     *        more than one deliberate meaning needs it for the same reason a {@code 409} does: the code is what a
     *        client branches on
     */
    public ServiceUnavailableException(String clientMessage, long retryAfterSeconds, String problemCode) {
        super(clientMessage, null, false, false);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
        this.problemCode = problemCode;
    }

    /** The stable slug of this failure, or null when the status slug names it well enough. */
    public String problemCode() {
        return problemCode;
    }

    public HttpHeaders responseHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        return headers;
    }
}
