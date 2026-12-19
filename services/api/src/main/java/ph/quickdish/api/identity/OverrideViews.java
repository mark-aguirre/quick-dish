package ph.quickdish.api.identity;

import java.time.Instant;
import java.util.UUID;

/** Response bodies of the manager override endpoint. */
public final class OverrideViews {

    private OverrideViews() {
    }

    /**
     * One manager's authority to perform one overridable act, as granted. It names neither the manager's email nor
     * the restaurant.
     *
     * @param token the single-use token, present only in the {@code 201} that minted this grant and null in the
     *        {@code 200} that replays a request key: a client that lost its token asks again with a fresh key
     */
    public record ManagerOverrideGrantView(UUID grantId, String permission, String grantedByDisplayName,
            Instant expiresAt, String token) {

        /** The token is a credential, so it never reaches a log line through a default {@code toString}. */
        @Override
        public String toString() {
            return "ManagerOverrideGrantView[grantId=%s, permission=%s, expiresAt=%s, token=<redacted>]"
                    .formatted(grantId, permission, expiresAt);
        }
    }

    /** Whether the grant was minted by this call or already existed for the request key. */
    public record GrantOutcome(ManagerOverrideGrantView grant, boolean created) {
    }
}
