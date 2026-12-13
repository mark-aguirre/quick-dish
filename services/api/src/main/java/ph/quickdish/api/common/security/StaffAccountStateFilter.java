package ph.quickdish.api.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import ph.quickdish.api.common.observability.RequestIdFilter;

/**
 * Refuses a verified access token whose account may no longer act: deactivated, deleted, or holding roles that
 * differ from the ones the token was signed with. A request that carries no staff token passes untouched.
 *
 * <p>This is what makes "lose access immediately" true. Revoking refresh tokens alone would leave a dismissed
 * cook watching live tickets until their fifteen-minute access token expired.
 *
 * <p>It is registered after {@code RateLimitFilter}, so a flood of requests carrying a revoked token spends the
 * caller's request budget rather than the database's time. The refusal is one {@code 401} with the problem type
 * {@code urn:quickdish:problem:session-ended}, which the console's proxy already handles: it refreshes once and
 * retries, so a demoted member continues under their current roles and a deactivated one lands on the sign-in
 * page.
 */
public final class StaffAccountStateFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(StaffAccountStateFilter.class);
    private static final String PROBLEM = """
            {"type":"urn:quickdish:problem:session-ended","title":"Unauthorized","status":401,\
            "detail":"Your access has changed. Sign in again.","requestId":"%s"}""";

    private final StaffAccessChecker checker;

    public StaffAccountStateFilter(StaffAccessChecker checker) {
        this.checker = checker;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken token) || !token.isAuthenticated()) {
            chain.doFilter(request, response);
            return;
        }
        Jwt jwt = token.getToken();
        UUID restaurantId = uuid(jwt.getClaimAsString(JwtService.CLAIM_RESTAURANT_ID));
        UUID userId = uuid(jwt.getClaimAsString(JwtClaimNames.SUB));
        if (restaurantId == null || userId == null) {
            // An incomplete token describes no staff member; the rest of the chain refuses it.
            chain.doFilter(request, response);
            return;
        }
        List<String> claimed = jwt.getClaimAsStringList(JwtService.CLAIM_ROLES);
        Set<String> tokenRoles = claimed == null ? Set.of() : Set.copyOf(claimed);
        if (checker.check(restaurantId, userId, tokenRoles) == StaffAccessChecker.Decision.ALLOWED) {
            chain.doFilter(request, response);
            return;
        }
        refuse(response);
    }

    private static void refuse(HttpServletResponse response) throws IOException {
        String requestId = MDC.get(RequestIdFilter.MDC_KEY);
        LOG.info("Staff request refused: the account is no longer active or its roles changed requestId={}",
                requestId);
        SecurityContextHolder.clearContext();
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(PROBLEM.formatted(requestId == null ? "" : requestId));
    }

    private static UUID uuid(String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
