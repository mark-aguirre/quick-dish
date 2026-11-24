package ph.quickdish.api.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UriUtils;
import ph.quickdish.api.common.security.ClientIpResolver;

/**
 * Throttles repeated failed scene-token lookups on the public {@code /api/public/v1/tables/{scene}/...} routes.
 *
 * <p>The throttle key is the trusted client address (see {@link ClientIpResolver}: forwarding headers count only
 * from configured proxies) plus a SHA-256 of the percent-decoded scene value, so attacker-chosen text of any length
 * costs fixed memory, an encoding trick cannot mint a new budget, and the raw token is never stored or logged. Five
 * failures inside five minutes block that one pair until the oldest failure ages out, with a {@code 429} that is
 * identical for every token, so it reveals nothing about which tokens exist.
 *
 * <p>Only a failed <em>scene</em> resolution counts: the controller reports it with {@link #recordSceneFailure}.
 * Successful scans, and misses on something other than the scene (such as an unknown image of a valid scene), never
 * count, so a restaurant's customers behind one shared address cannot lock each other out.
 */
@Component
public class PublicRateLimitFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(PublicRateLimitFilter.class);
    private static final String PREFIX = "/api/public/v1/tables/";
    private static final String FAILURE_ATTRIBUTE = PublicRateLimitFilter.class.getName() + ".sceneFailure";
    private static final int MAX_FAILURES = 5;
    private static final Duration WINDOW = Duration.ofMinutes(5);
    private static final int MAX_KEYS = 10_000;
    private static final Pattern SAFE_PATH = Pattern.compile("/[A-Za-z0-9/_.-]{0,200}");
    private static final String DETAIL = "Too many attempts. Try again later.";

    private final ClientIpResolver clientIps;
    private final FailureLimiter limiter;

    @Autowired
    public PublicRateLimitFilter(ClientIpResolver clientIps, Clock clock) {
        this(clientIps, clock, MAX_FAILURES, WINDOW, MAX_KEYS);
    }

    PublicRateLimitFilter(ClientIpResolver clientIps, Clock clock, int maxFailures, Duration window, int maxKeys) {
        this.clientIps = clientIps;
        this.limiter = new FailureLimiter(clock, maxFailures, window, maxKeys);
    }

    /** Called by the public controller when the scene value did not resolve to an active table. */
    public static void recordSceneFailure(HttpServletRequest request) {
        request.setAttribute(FAILURE_ATTRIBUTE, Boolean.TRUE);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return sceneSegment(request) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = key(clientIps.resolve(request), sceneSegment(request));
        Optional<Duration> blocked = limiter.blockedFor(key);
        if (blocked.isPresent()) {
            LOG.debug("Public scene lookups throttled method={}", request.getMethod());
            writeTooManyRequests(request, response, Math.max(1, blocked.get().plusMillis(999).toSeconds()));
            return;
        }
        chain.doFilter(request, response);
        if (Boolean.TRUE.equals(request.getAttribute(FAILURE_ATTRIBUTE))) {
            limiter.recordFailure(key);
        }
    }

    /** The decoded scene path segment of a public table route, or null when the request is not one. */
    private static String sceneSegment(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null || !uri.startsWith(PREFIX)) {
            return null;
        }
        int start = PREFIX.length();
        int end = uri.indexOf('/', start);
        if (end < 0 || end == start) {
            return null; // no sub-route, or an empty scene: not a scene lookup
        }
        String raw = uri.substring(start, end);
        try {
            return UriUtils.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return raw;
        }
    }

    private static String key(String clientIp, String scene) {
        return sha256Hex(clientIp + '\0' + sha256Hex(scene));
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static void writeTooManyRequests(HttpServletRequest request, HttpServletResponse response,
            long retryAfterSeconds) throws IOException {
        String requestId = ApiProblemHandler.safeRequestId(request.getHeader(ApiProblemHandler.REQUEST_ID_HEADER));
        String uri = request.getRequestURI();
        response.setStatus(429);
        response.setHeader("Retry-After", Long.toString(retryAfterSeconds));
        response.setHeader("Cache-Control", "no-store");
        response.setHeader(ApiProblemHandler.REQUEST_ID_HEADER, requestId);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(("{\"type\":\"urn:quickdish:problem:too-many-requests\","
                + "\"title\":\"Too Many Requests\",\"status\":429,\"detail\":\"%s\",\"instance\":\"%s\","
                + "\"requestId\":\"%s\"}").formatted(DETAIL, SAFE_PATH.matcher(uri).matches() ? uri : "/", requestId));
    }
}
