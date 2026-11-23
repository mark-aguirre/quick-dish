package ph.quickdish.api.common.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Renders every error as an RFC 9457 {@code application/problem+json} body with
 * {@code type}, {@code title}, {@code status}, {@code detail}, {@code instance} and
 * {@code requestId}. Server errors get a fixed generic detail; stack traces, exception
 * messages, query strings and tenant identifiers never reach the response (they go to the log,
 * keyed by the same request id).
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE - 10)
public class ApiProblemHandler extends ResponseEntityExceptionHandler {

    public static final String REQUEST_ID_HEADER = "X-Request-ID";

    private static final Logger LOG = LoggerFactory.getLogger(ApiProblemHandler.class);
    private static final String TYPE_PREFIX = "urn:quickdish:problem:";
    private static final String GENERIC_SERVER_DETAIL = "An unexpected error occurred.";
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final String REQUEST_ID_ATTRIBUTE = ApiProblemHandler.class.getName() + ".requestId";
    private static final Map<Integer, String> TYPE_SLUGS = Map.ofEntries(
            Map.entry(400, "bad-request"),
            Map.entry(401, "unauthorized"),
            Map.entry(403, "forbidden"),
            Map.entry(404, "not-found"),
            Map.entry(405, "method-not-allowed"),
            Map.entry(406, "not-acceptable"),
            Map.entry(409, "conflict"),
            Map.entry(415, "unsupported-media-type"),
            Map.entry(429, "too-many-requests"),
            Map.entry(500, "internal-error"));

    /** Last-resort handler: anything not handled by a more specific rule becomes an opaque 500. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> handleUnexpected(Exception exception, WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
        return handleExceptionInternal(exception, problem, new HttpHeaders(),
                HttpStatus.INTERNAL_SERVER_ERROR, request);
    }

    /** A deliberate, client-visible failure: the exception carries its own status and safe detail. */
    @ExceptionHandler(ApiProblemException.class)
    ResponseEntity<Object> handleApiProblem(ApiProblemException exception, WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(exception.status(), exception.getMessage());
        return handleExceptionInternal(exception, problem, new HttpHeaders(), exception.status(), request);
    }

    /** Adds the failing field names and constraint messages (never the rejected values). */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException exception, HttpHeaders headers, HttpStatusCode status,
            WebRequest request) {
        ProblemDetail problem = exception.getBody();
        List<Map<String, String>> errors = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> Map.of("field", error.getField(),
                        "message", Objects.toString(error.getDefaultMessage(), "is invalid")))
                .toList();
        problem.setProperty("errors", errors);
        return handleExceptionInternal(exception, problem, headers, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception exception, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        ProblemDetail problem = body instanceof ProblemDetail existing
                ? existing
                : ProblemDetail.forStatus(statusCode);
        String requestId = requestId(request);
        problem.setStatus(statusCode.value());
        problem.setType(URI.create(TYPE_PREFIX + typeSlug(statusCode.value())));
        problem.setTitle(title(statusCode));
        problem.setInstance(URI.create(path(request)));
        problem.setProperty("requestId", requestId);

        if (exception instanceof ResponseStatusException) {
            // The reason is developer-written free text; keep it in the log, not the response.
            problem.setDetail(title(statusCode));
        }
        if (statusCode.is5xxServerError()) {
            problem.setDetail(GENERIC_SERVER_DETAIL);
            LOG.error("Request failed requestId={} status={}", requestId, statusCode.value(), exception);
        } else {
            LOG.debug("Request rejected requestId={} status={} cause={}", requestId, statusCode.value(),
                    exception.getClass().getSimpleName());
        }

        HttpHeaders responseHeaders = new HttpHeaders();
        if (headers != null) {
            responseHeaders.putAll(headers);
        }
        responseHeaders.set(REQUEST_ID_HEADER, requestId);
        return super.handleExceptionInternal(exception, problem, responseHeaders, statusCode, request);
    }

    private static String typeSlug(int status) {
        return TYPE_SLUGS.getOrDefault(status, "http-" + status);
    }

    private static String title(HttpStatusCode statusCode) {
        HttpStatus resolved = HttpStatus.resolve(statusCode.value());
        return resolved != null ? resolved.getReasonPhrase() : "HTTP " + statusCode.value();
    }

    private static String path(WebRequest request) {
        if (request instanceof ServletWebRequest servletRequest) {
            HttpServletRequest http = servletRequest.getRequest();
            String uri = http.getRequestURI();
            return uri == null || uri.isEmpty() ? "/" : uri;
        }
        return "/";
    }

    /** Reuses a well-formed inbound X-Request-ID, otherwise generates one; stable for the request. */
    private static String requestId(WebRequest request) {
        Object existing = request.getAttribute(REQUEST_ID_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        if (existing instanceof String id) {
            return id;
        }
        String id = safeRequestId(request.getHeader(REQUEST_ID_HEADER));
        request.setAttribute(REQUEST_ID_ATTRIBUTE, id, RequestAttributes.SCOPE_REQUEST);
        return id;
    }

    /** Returns the inbound id when it is well formed, otherwise a newly generated one. */
    public static String safeRequestId(String inbound) {
        return inbound != null && SAFE_REQUEST_ID.matcher(inbound).matches()
                ? inbound
                : UUID.randomUUID().toString();
    }
}
