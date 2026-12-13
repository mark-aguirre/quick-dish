package ph.quickdish.api.common.security;

import java.util.Set;
import java.util.UUID;

/**
 * Answers, for one request, whether the account behind a verified access token may still act.
 *
 * <p>It is declared here and implemented in the identity feature, so {@link StaffAccountStateFilter} depends on
 * an interface and {@code common} never depends on a feature's entities or repositories.
 *
 * <p>It exists because an access token lives fifteen minutes: without this check a member who was deactivated or
 * demoted a moment ago would keep working for the rest of that quarter of an hour.
 */
public interface StaffAccessChecker {

    /** What the filter does with the request. */
    enum Decision {
        /** The account is active and its roles still match the token's. */
        ALLOWED,
        /** The account is no longer active, its roles changed, or it is gone: refuse with 401. */
        SESSION_ENDED
    }

    /**
     * Checks one request's token against the stored account.
     *
     * @param restaurantId the restaurant from the token's {@code restaurant_id} claim
     * @param userId the staff member from the token's {@code sub} claim
     * @param tokenRoles the roles the token was signed with
     */
    Decision check(UUID restaurantId, UUID userId, Set<String> tokenRoles);
}
