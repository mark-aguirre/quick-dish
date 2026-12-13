package ph.quickdish.api.testing;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Mints a staff access token for a staff member who really exists.
 *
 * <p>A signed token is no longer sufficient on its own: {@code StaffAccountStateFilter} reads the account behind
 * every authenticated request and refuses one that is gone, deactivated, or holding roles that differ from the
 * token's, which is what makes losing access take effect on the next request. A test that minted a token for a
 * random id would therefore be refused, so this helper stores the member first and signs for that row.
 */
public final class StaffTestTokens {

    private StaffTestTokens() {
    }

    /**
     * Stores an active staff member of the restaurant with exactly these roles and returns their access token.
     *
     * @param roles at least one of {@code ADMIN} and {@code KITCHEN}; the token and the row carry the same set
     */
    public static String issueFor(JwtService jwt, JdbcTemplate jdbc, UUID restaurantId, List<String> roles) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status)
                values (?, ?, ?, 'Test Staff', 'test-hash', ?::text[], 'ACTIVE')
                """, id, restaurantId, "staff-" + id + "@test.invalid", "{" + String.join(",", roles) + "}");
        return jwt.issue(id, new TenantId(restaurantId), roles).value();
    }
}
