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

    public ServiceUnavailableException(String clientMessage, long retryAfterSeconds) {
        super(clientMessage, null, false, false);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public HttpHeaders responseHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        return headers;
    }
}
