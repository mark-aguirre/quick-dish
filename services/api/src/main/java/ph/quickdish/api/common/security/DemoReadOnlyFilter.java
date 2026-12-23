package ph.quickdish.api.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import ph.quickdish.api.common.observability.RequestIdFilter;
import ph.quickdish.api.identity.StaffRole;

/**
 * Refuses every state-changing request made with a {@code DEMO} access token. The public "Explore demo" session is
 * read-only, and this is the layer that makes that a fact rather than a claim about the console's buttons.
 *
 * <p>The rule is one line of policy and there is <strong>no allowlist</strong>: a verified token whose
 * {@code roles} claim contains {@code DEMO} may use {@code GET}, {@code HEAD} and {@code OPTIONS} and nothing
 * else. That is what makes it deny-by-default. A write endpoint added next month is refused for a demo session on
 * the day it is written, with nobody remembering this feature, which an allowlist of paths could never promise.
 * The permission matrix is the second, independent layer: {@code StaffPermissions.DEMO_GRANTED} names what a demo
 * session may even read.
 *
 * <p>Session logout and refresh need no exception. {@code /api/staff/v1/auth/refresh} and {@code /logout} are
 * {@code permitAll} and carry their token in the body rather than in an {@code Authorization} header, so they
 * never reach an authenticated {@code DEMO} principal: this filter passes them through at its first check,
 * exactly as it passes through every public route.
 *
 * <p>Registered after {@link StaffAccountStateFilter}, so the token is verified, the account behind it has been
 * confirmed and the rate limiter has already charged the caller, and still before authorization. The problem body
 * is written here, as {@code StaffAccountStateFilter} writes its own, so a refusal can never become a 500.
 */
public final class DemoReadOnlyFilter extends OncePerRequestFilter {

    /** The methods a demo session may use. Everything else is refused, whatever the path. */
    private static final Set<String> SAFE_METHODS =
            Set.of(HttpMethod.GET.name(), HttpMethod.HEAD.name(), HttpMethod.OPTIONS.name());

    private static final String PROBLEM = """
            {"type":"urn:quickdish:problem:demo-read-only","title":"Forbidden","status":403,\
            "detail":"The demo account is read-only.","requestId":"%s"}""";

    private static final Logger LOG = LoggerFactory.getLogger(DemoReadOnlyFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (SAFE_METHODS.contains(request.getMethod()) || !isDemoSession()) {
            chain.doFilter(request, response);
            return;
        }
        refuse(request, response);
    }

    /** True when the request carries a verified staff token whose signed roles include {@code DEMO}. */
    private static boolean isDemoSession() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken token) || !token.isAuthenticated()) {
            return false;
        }
        List<String> roles = token.getToken().getClaimAsStringList(JwtService.CLAIM_ROLES);
        return roles != null && roles.contains(StaffRole.DEMO.name());
    }

    private static void refuse(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String requestId = MDC.get(RequestIdFilter.MDC_KEY);
        // Method and path only: enough to see which control a visitor reached, and no token material.
        LOG.info("Demo session refused a state-changing request method={} path={} requestId={}",
                request.getMethod(), request.getRequestURI(), requestId);
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(PROBLEM.formatted(requestId == null ? "" : requestId));
    }
}
