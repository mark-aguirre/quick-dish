package ph.quickdish.api.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Binds {@link TenantContext} for the duration of a request, and only from the {@code restaurant_id}
 * claim of a JWT that the resource-server filter has already verified. Nothing else (headers, query
 * parameters, bodies) can select a tenant. Requests without a verified staff token run with no tenant,
 * so tenant-scoped repository calls fail closed. The binding is removed when the request ends.
 *
 * <p>It is created by {@link SecurityConfiguration} and deliberately not a bean, so the servlet
 * container does not also register it outside the security filter chain.
 */
final class TenantContextFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        TenantId tenant = verifiedTenant(SecurityContextHolder.getContext().getAuthentication());
        if (tenant == null) {
            chain.doFilter(request, response);
            return;
        }
        try {
            TenantContext.runAs(tenant, () -> {
                try {
                    chain.doFilter(request, response);
                } catch (IOException | ServletException e) {
                    throw new FilterFailure(e);
                }
                return null;
            });
        } catch (FilterFailure failure) {
            if (failure.getCause() instanceof IOException io) {
                throw io;
            }
            throw (ServletException) failure.getCause();
        }
    }

    private static TenantId verifiedTenant(Authentication authentication) {
        if (authentication instanceof JwtAuthenticationToken token && token.isAuthenticated()) {
            String claim = token.getToken().getClaimAsString(JwtService.CLAIM_RESTAURANT_ID);
            if (claim != null) {
                try {
                    return new TenantId(UUID.fromString(claim));
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static final class FilterFailure extends RuntimeException {
        FilterFailure(Exception cause) {
            super(cause);
        }
    }
}
