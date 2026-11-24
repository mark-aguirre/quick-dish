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
 * <p>Two budgets apply to every request, both over a sliding five minutes, both keyed on the trusted client address
 * (see {@link ClientIpResolver}: forwarding headers count only from configured proxies):
 * <ul>
 *   <li>per address and token: 5 failures. This stops hammering one token. The key is a SHA-256 of the address and
 *       of the percent-decoded scene, so text of any length costs fixed memory, an encoding trick cannot mint a
 *       new budget, and the raw token is never stored or logged.</li>
 *   <li>per address, whatever the token: 30 failures (the documented V1 threshold). Without it every distinct
 *       guessed token would get a fresh per-token budget. The allowance is high enough that a restaurant's
 *       customers behind one Wi-Fi address who mistype or scan an old QR code do not lock each other out.</li>
 * </ul>
 * Reaching either budget blocks the request with a {@code 429} that is identical for every token and reveals nothing
 * about which tokens exist. The block on a budget lifts when its oldest failure leaves the window.
 *
 * <p>Accounting is reservation based so it holds under concurrency and errors. Admission reserves a slot in both
 * budgets under one lock, so simultaneous invalid requests cannot all pass before any is recorded. The controller
 * then reports the outcome of the scene lookup: {@link #recordSceneFailure} turns the reservation into a failure at
 * the moment the lookup fails (before any exception propagates), and {@link #recordSceneResolved} gives it back. A
 * {@code finally} block gives back anything still held, so an exception elsewhere (storage down, a bug) can neither
 * leak a reservation nor count against the client. Only a failed <em>scene</em> resolution counts: successful scans,
 * and misses on something other than the scene (such as an unknown image of a valid scene), never consume or
 * retain budget.
 */
@Component
public class PublicRateLimitFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(PublicRateLimitFilter.class);
    private static final String PREFIX = "/api/public/v1/tables/";
    private static final String ATTEMPT_ATTRIBUTE = PublicRateLimitFilter.class.getName() + ".attempt";
    /** Failures one address and token may cause in the window. */
    static final int MAX_FAILURES_PER_TOKEN = 5;
    /** Failures one address may cause in the window across all tokens: the documented V1 threshold. */
    static final int MAX_FAILURES_PER_CLIENT = 30;
    private static final Duration WINDOW = Duration.ofMinutes(5);
    private static final int MAX_KEYS = 10_000;
    private static final Pattern SAFE_PATH = Pattern.compile("/[A-Za-z0-9/_.-]{0,200}");
    private static final String DETAIL = "Too many attempts. Try again later.";
    private final ClientIpResolver clientIps;
    private final FailureLimiter tokenLimiter;
    private final FailureLimiter clientLimiter;

    @Autowired
    public PublicRateLimitFilter(ClientIpResolver clientIps, Clock clock) {
        this(clientIps, clock, MAX_FAILURES_PER_TOKEN, MAX_FAILURES_PER_CLIENT, WINDOW, MAX_KEYS);
    }

    PublicRateLimitFilter(ClientIpResolver clientIps, Clock clock, int maxPerToken, int maxPerClient,
            Duration window, int maxKeys) {
        this.clientIps = clientIps;
        this.tokenLimiter = new FailureLimiter(clock, maxPerToken, window, maxKeys);
        this.clientLimiter = new FailureLimiter(clock, maxPerClient, window, maxKeys);
    }

    /**
     * Called by the public controller the moment the scene value did not resolve to an active table, before it
     * throws. Counts one failure against both budgets of this request. Does nothing outside the filtered routes.
     */
    public static void recordSceneFailure(HttpServletRequest request) {
        Attempt attempt = attemptOf(request);
        if (attempt != null) {
            attempt.fail();
        }
    }

    /** Called by the public controller once the scene resolved, so the request stops holding budget. */
    public static void recordSceneResolved(HttpServletRequest request) {
        Attempt attempt = attemptOf(request);
        if (attempt != null) {
            attempt.release();
        }
    }

    /** Forgets all failure state. For tests and operator recovery. */
    public void reset() {
        tokenLimiter.clear();
        clientLimiter.clear();
    }

    int trackedKeys() {
        return tokenLimiter.trackedKeys() + clientLimiter.trackedKeys();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return sceneSegment(request) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String client = clientIps.resolve(request);
        FailureLimiter.Reservation perClient = clientLimiter.reserve(sha256Hex(client));
        String tokenKey = sha256Hex(client + '\0' + sha256Hex(sceneSegment(request)));
        FailureLimiter.Reservation perToken = tokenLimiter.reserve(tokenKey);
        Optional<Duration> blocked = longest(perClient.blockedFor(), perToken.blockedFor());
        if (blocked.isPresent()) {
            perClient.release();
            perToken.release();
            LOG.debug("Public scene lookups throttled method={}", request.getMethod());
            writeTooManyRequests(request, response, Math.max(1, blocked.get().plusMillis(999).toSeconds()));
            return;
        }
        Attempt attempt = new Attempt(perClient, perToken);
        request.setAttribute(ATTEMPT_ATTRIBUTE, attempt);
        try {
            chain.doFilter(request, response);
        } finally {
            attempt.release();
        }
    }

    private static Attempt attemptOf(HttpServletRequest request) {
        return request.getAttribute(ATTEMPT_ATTRIBUTE) instanceof Attempt attempt ? attempt : null;
    }

    private static Optional<Duration> longest(Optional<Duration> first, Optional<Duration> second) {
        if (first.isPresent() && second.isPresent()) {
            return first.get().compareTo(second.get()) >= 0 ? first : second;
        }
        return first.isPresent() ? first : second;
    }

    /** The reservations one admitted request holds in the two budgets; settling is idempotent. */
    private record Attempt(FailureLimiter.Reservation perClient, FailureLimiter.Reservation perToken) {
        void fail() {
            perClient.fail();
            perToken.fail();
        }

        void release() {
            perClient.release();
            perToken.release();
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
