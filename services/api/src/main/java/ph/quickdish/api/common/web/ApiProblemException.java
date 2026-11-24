package ph.quickdish.api.common.web;

import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

/**
 * A deliberate client-facing failure. Unlike an unexpected exception, its message is written
 * for the caller and is returned as the RFC 9457 {@code detail}. The message must never contain
 * secrets, tenant identifiers of other tenants, or internal details.
 */
public class ApiProblemException extends RuntimeException {

    private final HttpStatus status;

    public ApiProblemException(HttpStatus status, String clientMessage) {
        super(clientMessage);
        this.status = Objects.requireNonNull(status, "status");
        if (!status.is4xxClientError()) {
            throw new IllegalArgumentException("Only client errors may carry a client-visible message");
        }
    }

    public HttpStatus status() {
        return status;
    }

    /** Extra response headers this failure requires (for example Retry-After). Empty by default. */
    public HttpHeaders responseHeaders() {
        return new HttpHeaders();
    }
}
