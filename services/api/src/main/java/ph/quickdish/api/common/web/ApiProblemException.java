package ph.quickdish.api.common.web;

import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

/**
 * A deliberate client-facing failure. Unlike an unexpected exception, its message is written
 * for the caller and is returned as the RFC 9457 {@code detail}. The message must never contain
 * secrets, tenant identifiers of other tenants, or internal details.
 *
 * <p>A failure may also carry a <em>problem code</em>, which {@code ApiProblemHandler} renders as the problem
 * {@code type} instead of the status slug. That is what a client branches on when one status has more than one
 * deliberate meaning (for example {@code ordering-paused} on a {@code 423}).
 */
public class ApiProblemException extends RuntimeException {

    private static final Pattern PROBLEM_CODE = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");

    private final HttpStatus status;
    private final String problemCode;

    public ApiProblemException(HttpStatus status, String clientMessage) {
        this(status, clientMessage, null);
    }

    /** @param problemCode the stable slug of this failure, or null to use the status slug */
    public ApiProblemException(HttpStatus status, String clientMessage, String problemCode) {
        super(clientMessage);
        this.status = Objects.requireNonNull(status, "status");
        if (!status.is4xxClientError()) {
            throw new IllegalArgumentException("Only client errors may carry a client-visible message");
        }
        if (problemCode != null && !PROBLEM_CODE.matcher(problemCode).matches()) {
            throw new IllegalArgumentException("A problem code must be lowercase words joined by single hyphens");
        }
        this.problemCode = problemCode;
    }

    public HttpStatus status() {
        return status;
    }

    /** The stable slug of this failure, or null when the status slug names it well enough. */
    public String problemCode() {
        return problemCode;
    }

    /** Extra response headers this failure requires (for example Retry-After). Empty by default. */
    public HttpHeaders responseHeaders() {
        return new HttpHeaders();
    }
}
