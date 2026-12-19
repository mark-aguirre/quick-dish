package ph.quickdish.api.identity;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The authenticated staff member behind the current request, read from a verified access token. The
 * restaurant here is the only tenant a request may act on; request parameters never override it.
 */
public record CurrentStaff(UUID userId, TenantId restaurantId, Set<StaffRole> roles) {
    public CurrentStaff {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(restaurantId, "restaurantId");
        roles = Set.copyOf(roles);
    }

    /**
     * Reads the staff identity from the signed claims of a verified token.
     *
     * @throws BadCredentialsException when a claim is missing or names an unknown role
     */
    public static CurrentStaff from(Jwt jwt) {
        try {
            List<String> names = jwt.getClaimAsStringList(JwtService.CLAIM_ROLES);
            Set<StaffRole> roles = EnumSet.noneOf(StaffRole.class);
            for (String name : names) {
                roles.add(StaffRole.parse(name).orElseThrow(() -> new IllegalArgumentException("unknown role")));
            }
            return new CurrentStaff(
                    UUID.fromString(jwt.getClaimAsString(JwtClaimNames.SUB)),
                    new TenantId(UUID.fromString(jwt.getClaimAsString(JwtService.CLAIM_RESTAURANT_ID))),
                    roles);
        } catch (RuntimeException e) {
            throw new BadCredentialsException("The access token does not describe a staff member");
        }
    }

    /**
     * The staff member authenticated for the current request.
     *
     * @throws AuthenticationCredentialsNotFoundException when no staff token authenticated the request
     */
    public static CurrentStaff current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token && token.isAuthenticated()) {
            return from(token.getToken());
        }
        throw new AuthenticationCredentialsNotFoundException("No staff member is authenticated");
    }

    public boolean hasRole(StaffRole role) {
        return roles.contains(role);
    }

    /**
     * Whether this member holds the permission outright, from the one matrix. A service that shapes a payload by
     * what the caller may see asks this rather than naming a role, so widening a role never leaves a field behind.
     */
    public boolean holds(StaffPermission permission) {
        return StaffPermissions.holds(roles, permission);
    }
}
