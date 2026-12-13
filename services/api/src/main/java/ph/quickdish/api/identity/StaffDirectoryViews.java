package ph.quickdish.api.identity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What an administrator reads back about their team. No view carries a password, a hash, a token, a token digest
 * or a restaurant id: the restaurant is the one in the caller's own access token.
 */
public final class StaffDirectoryViews {

    private StaffDirectoryViews() {
    }

    /**
     * @param roles sorted, so a list and a retry read the same
     * @param inviteExpiresAt when this member's pending invitation expires, or null when none is pending
     */
    public record StaffMemberView(
            UUID id,
            String email,
            String displayName,
            List<String> roles,
            StaffMemberStatus status,
            Instant inviteExpiresAt,
            Instant createdAt,
            Instant updatedAt) {
    }

    public record StaffMemberPageView(
            List<StaffMemberView> items,
            int page,
            int size,
            long totalElements,
            int totalPages) {
    }
}
