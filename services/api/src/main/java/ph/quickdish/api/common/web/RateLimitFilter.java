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
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.observability.RequestIdFilter;
import ph.quickdish.api.common.security.ClientIpResolver;
import ph.quickdish.api.common.security.JwtService;

/**
 * Sheds load before a request reaches a controller. Every request belongs to exactly one category, each category has
 * its own budget ({@link RateLimitProperties}) and its own key table, so one category can never spend another's
 * allowance:
 * <ul>
 *   <li>{@code auth} — {@code /api/staff/v1/auth}: sign-in, sign-up, refresh and sign-out. The tightest budget,
 *       because these are the credential-guessing routes. {@code LoginThrottle} and {@code SignupThrottle} still
 *       count failures per account; this counts attempts whatever their outcome.</li>
 *   <li>{@code staff} — an authenticated request to {@code /api/staff}: the console, the kitchen board and its
 *       transitions.</li>
 *   <li>{@code public-read} — a diner reading a table menu or a product image ({@code GET}/{@code HEAD} on
 *       {@code /api/public}). The widest budget: a menu page fetches many images.</li>
 *   <li>{@code public-write} — a diner's quote, checkout or payment start ({@code /api/public}, other methods).</li>
 *   <li>{@code other} — everything else, including an unauthenticated request to a staff path.</li>
 * </ul>
 *
 * <p>{@code /actuator}, {@code /api/internal}, {@code /api/webhooks} and {@code /api/test} are never limited:
 * probes, operator calls, PayMongo's webhook deliveries and the local fixture routes are not client-paced traffic,
 * and refusing a webhook would cost a payment confirmation. Each of those prefixes is guarded by something stronger
 * than a rate limit (an operator key, an HMAC signature, or not being routed publicly at all).
 *
 * <p>The key is a SHA-256 of the trusted client address ({@link ClientIpResolver}: a forwarding header counts only
 * from a configured proxy), so attacker-controlled text costs fixed memory and no address is ever stored or logged.
 * An authenticated staff request keys on the restaurant and the staff member from the verified token instead, so one
 * restaurant can never consume another's budget, and one member's script cannot lock out their colleagues.
 *
 * <p>It is created by {@code SecurityConfiguration} and deliberately not a bean, so the servlet container does not
 * also register it outside the security filter chain (see {@code TenantContextFilter}). Its position is after
 * {@code BearerTokenAuthenticationFilter}: the token is verified by then, so the staff key can use its claims, and
 * it still runs before authorization, so a request that would be refused is counted too.
 */
public final class RateLimitFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final String DETAIL = "Too many requests. Try again later.";
    private static final String AUTH_PREFIX = "/api/staff/v1/auth";
    private static final String STAFF_PREFIX = "/api/staff";
    private static final String PUBLIC_PREFIX = "/api/public";
    private static final List<String> UNLIMITED_PREFIXES =
            List.of("/actuator", "/api/internal", "/api/webhooks", "/api/test");
    private static final Duration WARN_INTERVAL = Duration.ofMinutes(1);

    private final boolean enabled;
    private final ClientIpResolver clientIps;
    private final Clock clock;
    private final QuickDishMetrics metrics;
    private final Category auth;
    private final Category staff;
    private final Category publicRead;
    private final Category publicWrite;
    private final Category other;
    private final List<Category> categories;
    private final Map<String, Instant> lastWarn = new ConcurrentHashMap<>();

    public RateLimitFilter(RateLimitProperties properties, ClientIpResolver clientIps, Clock clock,
            QuickDishMetrics metrics) {
        this.enabled = properties.enabled();
        this.clientIps = clientIps;
        this.clock = clock;
        this.metrics = metrics;
        int maxKeys = properties.maxKeysPerCategory();
        this.auth = category("auth", properties.auth(), clock, maxKeys);
        this.staff = category("staff", properties.staff(), clock, maxKeys);
        this.publicRead = category("public-read", properties.publicRead(), clock, maxKeys);
        this.publicWrite = category("public-write", properties.publicWrite(), clock, maxKeys);
        this.other = category("other", properties.other(), clock, maxKeys);
        this.categories = List.of(auth, staff, publicRead, publicWrite, other);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!enabled) {
            return true;
        }
        String path = path(request);
        return UNLIMITED_PREFIXES.stream().anyMatch(prefix -> isWithin(path, prefix));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String staffIdentity = staffIdentity(SecurityContextHolder.getContext().getAuthentication());
        Category category = classify(path(request), request.getMethod(), staffIdentity != null);
        String key = sha256Hex(category == staff ? staffIdentity : clientIps.resolve(request));
        TokenBucketLimiter.Decision decision = category.limiter().tryConsume(key);
        if (decision.untracked()) {
            metrics.rateLimitUntracked();
        }
        if (decision.admitted()) {
            chain.doFilter(request, response);
            return;
        }
        metrics.rateLimitRejected(category.name());
        metrics.rateLimitTrackedKeys(trackedKeys());
        log(category.name(), request.getMethod());
        long retryAfterSeconds = Math.max(1, decision.retryAfter().plusMillis(999).toSeconds());
        TooManyRequestsResponse.write(request, response, retryAfterSeconds, DETAIL, category.limit());
    }

    int trackedKeys() {
        int total = 0;
        for (Category category : categories) {
            total += category.limiter().trackedKeys();
        }
        return total;
    }

    private Category classify(String path, String method, boolean authenticatedStaff) {
        if (isWithin(path, AUTH_PREFIX)) {
            return auth;
        }
        if (isWithin(path, STAFF_PREFIX)) {
            return authenticatedStaff ? staff : other;
        }
        if (isWithin(path, PUBLIC_PREFIX)) {
            return "GET".equals(method) || "HEAD".equals(method) ? publicRead : publicWrite;
        }
        return other;
    }

    /**
     * The restaurant and staff member of a verified staff token, or null when the request carries none. Both claims
     * are required: an incomplete token is keyed by address like any other anonymous caller.
     */
    private static String staffIdentity(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken token) || !token.isAuthenticated()) {
            return null;
        }
        Jwt jwt = token.getToken();
        String restaurantId = jwt.getClaimAsString(JwtService.CLAIM_RESTAURANT_ID);
        String subject = jwt.getSubject();
        return restaurantId == null || subject == null ? null : restaurantId + '\0' + subject;
    }

    /** At most one warning per category per minute, so a flood cannot flood the log; the rest is debug. */
    private void log(String category, String method) {
        String requestId = MDC.get(RequestIdFilter.MDC_KEY);
        if (dueForWarning(category)) {
            LOG.warn("Rate limit refusing requests category={} method={} requestId={}", category, method, requestId);
        } else {
            LOG.debug("Rate limit refused a request category={} method={} requestId={}", category, method, requestId);
        }
    }

    private boolean dueForWarning(String category) {
        Instant now = clock.instant();
        Instant last = lastWarn.get(category);
        if (last != null && last.plus(WARN_INTERVAL).isAfter(now)) {
            return false;
        }
        lastWarn.put(category, now);
        return true;
    }

    /**
     * The path as Spring MVC will route it: decoded, with path parameters ({@code ;x=1}) and duplicate slashes
     * removed. Using the router's own view prevents spellings that reach the controller but not this filter.
     */
    private static String path(HttpServletRequest request) {
        return UrlPathHelper.defaultInstance.getPathWithinApplication(request);
    }

    private static boolean isWithin(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    private static Category category(String name, RateLimitProperties.Rule rule, Clock clock, int maxKeys) {
        return new Category(name, rule.limit(), new TokenBucketLimiter(clock, rule.limit(), rule.window(), maxKeys));
    }

    /** One budget and the keys spending it. */
    private record Category(String name, int limit, TokenBucketLimiter limiter) {
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
