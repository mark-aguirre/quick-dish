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
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import ph.quickdish.api.common.observability.RequestIdFilter;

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
    private static final String UNAUTHORIZED_DETAIL = "A valid access token is required.";
    private static final String FORBIDDEN_DETAIL = "You do not have permission to do this.";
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
            Map.entry(423, "locked"),
            Map.entry(429, "too-many-requests"),
            Map.entry(500, "internal-error"),
            Map.entry(503, "service-unavailable"));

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
        return handleExceptionInternal(exception, problem, exception.responseHeaders(), exception.status(), request);
    }

    /** A temporary dependency failure the caller may retry: a client-visible detail and a Retry-After header. */
    @ExceptionHandler(ServiceUnavailableException.class)
    ResponseEntity<Object> handleServiceUnavailable(ServiceUnavailableException exception, WebRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                exception.getMessage());
        return handleExceptionInternal(exception, problem, exception.responseHeaders(),
                HttpStatus.SERVICE_UNAVAILABLE, request);
    }

    /**
     * Authentication failure raised inside a controller or service. Failures in the security filter chain are
     * rendered by the chain's own entry point; this keeps the catch-all handler from turning one into a 500.
     */
    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<Object> handleAuthentication(AuthenticationException exception, WebRequest request) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        return handleExceptionInternal(exception, ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
                UNAUTHORIZED_DETAIL), headers, HttpStatus.UNAUTHORIZED, request);
    }

    /** Method-security denial: 403 for a signed-in caller, 401 when there is no authenticated caller at all. */
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Object> handleAccessDenied(AccessDeniedException exception, WebRequest request) {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        boolean signedIn = caller != null && caller.isAuthenticated()
                && !(caller instanceof AnonymousAuthenticationToken);
        if (!signedIn) {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            return handleExceptionInternal(exception, ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
                    UNAUTHORIZED_DETAIL), headers, HttpStatus.UNAUTHORIZED, request);
        }
        return handleExceptionInternal(exception, ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN,
                FORBIDDEN_DETAIL), new HttpHeaders(), HttpStatus.FORBIDDEN, request);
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
        problem.setType(URI.create(TYPE_PREFIX + typeOf(exception, statusCode.value())));
        problem.setTitle(title(statusCode));
        problem.setInstance(URI.create(path(request)));
        problem.setProperty("requestId", requestId);

        if (exception instanceof ResponseStatusException) {
            // The reason is developer-written free text; keep it in the log, not the response.
            problem.setDetail(title(statusCode));
        }
        if (exception instanceof ServiceUnavailableException) {
            LOG.warn("Request temporarily unavailable requestId={} status={}", requestId, statusCode.value());
        } else if (statusCode.is5xxServerError()) {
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

    /** A deliberate failure's own problem code when it carries one, otherwise the slug of the status. */
    private static String typeOf(Exception exception, int status) {
        if (exception instanceof ApiProblemException problem && problem.problemCode() != null) {
            return problem.problemCode();
        }
        if (exception instanceof ServiceUnavailableException unavailable && unavailable.problemCode() != null) {
            return unavailable.problemCode();
        }
        return typeSlug(status);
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
        String correlated = MDC.get(RequestIdFilter.MDC_KEY);
        String id = correlated != null ? correlated : safeRequestId(request.getHeader(REQUEST_ID_HEADER));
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
