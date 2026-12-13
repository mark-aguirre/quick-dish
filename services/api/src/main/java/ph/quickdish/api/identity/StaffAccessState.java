package ph.quickdish.api.identity;

import java.sql.Array;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.security.StaffAccessChecker;

/**
 * Decides, for every authenticated staff request, whether the account behind the token may still act.
 *
 * <p>It is one primary-key read of a table that holds a handful of rows per restaurant, and there is deliberately
 * no cache: a staff request already runs several queries, so this read is noise next to them, and it is correct
 * with any number of replicas and with no staleness window at all, which is the whole point of the check.
 *
 * <p>Hand-written SQL reads exactly the two columns the decision needs (the status text and the {@code text[]} of
 * roles), both scoped by restaurant id, so the check can never match another tenant's member.
 */
@Component
class StaffAccessState implements StaffAccessChecker {

    private static final String SQL = """
            select status, roles from staff_users where restaurant_id = :restaurantId and id = :userId
            """;

    private final JdbcClient jdbc;

    StaffAccessState(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public Decision check(UUID restaurantId, UUID userId, Set<String> tokenRoles) {
        return jdbc.sql(SQL)
                .param("restaurantId", restaurantId)
                .param("userId", userId)
                .query((row, index) -> decide(row.getString("status"), roles(row.getArray("roles")), tokenRoles))
                .optional()
                // No row means the member was removed with their restaurant, so the token describes nobody.
                .orElse(Decision.SESSION_ENDED);
    }

    private static Decision decide(String status, Set<String> storedRoles, Set<String> tokenRoles) {
        if (!StaffMemberStatus.ACTIVE.name().equals(status)) {
            return Decision.SESSION_ENDED;
        }
        // A token signed with roles the member no longer holds must not authorize anything: refusing sends the
        // console through one refresh, which mints a token with the current roles.
        return storedRoles.equals(tokenRoles) ? Decision.ALLOWED : Decision.SESSION_ENDED;
    }

    private static Set<String> roles(Array array) {
        if (array == null) {
            return Set.of();
        }
        try {
            Object values = array.getArray();
            Set<String> roles = new HashSet<>();
            if (values instanceof Object[] names) {
                for (Object name : names) {
                    if (name != null) {
                        roles.add(name.toString());
                    }
                }
            }
            return roles;
        } catch (SQLException e) {
            throw new StaffRolesUnreadableException(e);
        }
    }

    /** The roles column could not be read, which is a database fault, not a decision about the caller. */
    static final class StaffRolesUnreadableException extends DataAccessException {
        StaffRolesUnreadableException(SQLException cause) {
            super("The staff member's roles could not be read", cause);
        }
    }
}
