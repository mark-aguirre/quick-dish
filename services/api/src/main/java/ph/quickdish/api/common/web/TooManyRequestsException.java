package ph.quickdish.api.common.web;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

/** A 429 that tells the caller how long to wait through the {@code Retry-After} header. */
public class TooManyRequestsException extends ApiProblemException {
    private final long retryAfterSeconds;

    public TooManyRequestsException(String clientMessage, long retryAfterSeconds) {
        this(clientMessage, retryAfterSeconds, null);
    }

    /**
     * @param problemCode the stable slug of this refusal, so a caller can tell one 429 from another, or null to
     *        render the status slug {@code too-many-requests}
     */
    public TooManyRequestsException(String clientMessage, long retryAfterSeconds, String problemCode) {
        super(HttpStatus.TOO_MANY_REQUESTS, clientMessage, problemCode);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    @Override
    public HttpHeaders responseHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        return headers;
    }
}
