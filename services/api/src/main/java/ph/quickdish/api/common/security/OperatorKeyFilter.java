package ph.quickdish.api.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;
import ph.quickdish.api.common.web.ApiProblemHandler;

/**
 * Guards {@code /api/internal/**} with the {@code X-Operator-Key} header. The filter and the
 * internal controllers exist only when {@code QUICKDISH_OPERATOR_KEY} is configured. Keys are
 * compared by SHA-256 digest with {@link MessageDigest#isEqual}, which takes constant time and
 * hides the key length. A missing, repeated or wrong key is an identical 401; the presented value
 * is never logged or echoed.
 */
@Component
@ConditionalOnOperatorKey
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class OperatorKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Operator-Key";
    static final int MIN_KEY_LENGTH = 32;

    private static final Logger LOG = LoggerFactory.getLogger(OperatorKeyFilter.class);
    private static final String INTERNAL_PREFIX = "/api/internal";
    private static final int MAX_PRESENTED_LENGTH = 512;
    private static final Pattern SAFE_PATH = Pattern.compile("/[A-Za-z0-9/_.-]{0,200}");

    private final byte[] expectedDigest;

    public OperatorKeyFilter(@Value("${" + ConditionalOnOperatorKey.PROPERTY + ":}") String operatorKey) {
        if (operatorKey == null || operatorKey.isBlank()) {
            throw new IllegalArgumentException("An operator key is required");
        }
        String key = operatorKey.strip();
        if (key.length() < MIN_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "QUICKDISH_OPERATOR_KEY must be at least " + MIN_KEY_LENGTH + " characters");
        }
        this.expectedDigest = sha256(key);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = internalPath(request);
        return !(path.equals(INTERNAL_PREFIX) || path.startsWith(INTERNAL_PREFIX + "/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store");
        if (!keyMatches(request)) {
            LOG.warn("Operator key rejected method={} path={}", request.getMethod(), safePath(request));
            reject(request, response);
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean keyMatches(HttpServletRequest request) {
        List<String> presented = Collections.list(request.getHeaders(HEADER));
        if (presented.size() != 1 || presented.get(0).length() > MAX_PRESENTED_LENGTH) {
            // Still hash something so a missing header does not return noticeably faster.
            MessageDigest.isEqual(expectedDigest, sha256(""));
            return false;
        }
        return MessageDigest.isEqual(expectedDigest, sha256(presented.get(0)));
    }

    private void reject(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String requestId = ApiProblemHandler.safeRequestId(request.getHeader(ApiProblemHandler.REQUEST_ID_HEADER));
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "OperatorKey");
        response.setHeader(ApiProblemHandler.REQUEST_ID_HEADER, requestId);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(("{\"type\":\"urn:quickdish:problem:unauthorized\",\"title\":\"Unauthorized\","
                + "\"status\":401,\"detail\":\"A valid operator key is required.\",\"instance\":\"%s\","
                + "\"requestId\":\"%s\"}").formatted(safePath(request), requestId));
    }

    /**
     * The path as Spring MVC will route it: decoded, with path parameters ({@code ;x=1}) and
     * duplicate slashes removed. Using the router's own view prevents spellings that reach the
     * controller but not this filter.
     */
    private static String internalPath(HttpServletRequest request) {
        return UrlPathHelper.defaultInstance.getPathWithinApplication(request);
    }

    private static String safePath(HttpServletRequest request) {
        String path = internalPath(request);
        return SAFE_PATH.matcher(path).matches() ? path : INTERNAL_PREFIX;
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}