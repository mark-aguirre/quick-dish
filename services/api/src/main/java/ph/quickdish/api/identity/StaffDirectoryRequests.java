package ph.quickdish.api.identity;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Set;

/**
 * What a caller may send to the staff and credential routes. Shape and bounds are checked here by bean
 * validation; the rules that span rows (a unique email, at least one active administrator, nobody changing their
 * own access) are checked by {@link StaffDirectoryService}, which sees the whole team.
 *
 * <p>Every record that carries a credential redacts it in {@code toString()}, so no accidental log line can
 * contain a password or a single-use link.
 */
public final class StaffDirectoryRequests {

    /** Exactly 32 random bytes as unpadded Base64url, the same shape refresh tokens use. */
    static final String TOKEN_PATTERN = "^[A-Za-z0-9_-]{43}$";

    private StaffDirectoryRequests() {
    }

    /**
     * @param email the person's address; it receives the invitation, so it must be theirs
     * @param displayName the name the console shows
     * @param roles what they may open; at least one
     */
    public record InviteRequest(
            @NotNull @Size(min = 3, max = 254) String email,
            @NotNull @Size(min = 1, max = 120) String displayName,
            @NotEmpty @Size(max = 2) Set<StaffRole> roles) {
    }

    /** A whole-set replace of one member's roles. */
    public record RolesRequest(@NotEmpty @Size(max = 2) Set<StaffRole> roles) {
    }

    /** Accepting an invitation: the link's token plus the password the person chose. */
    public record InvitationAcceptRequest(
            @NotNull @Size(min = 1, max = 100) String restaurantSlug,
            @NotNull @Pattern(regexp = TOKEN_PATTERN) String token,
            @NotNull @Size(min = 12, max = 128) String password) {

        @Override
        public String toString() {
            return "InvitationAcceptRequest[restaurantSlug=%s, token=<redacted>, password=<redacted>]"
                    .formatted(restaurantSlug);
        }
    }

    /** Asking for a reset link. The answer never depends on whether this pair names an account. */
    public record PasswordResetRequest(
            @NotNull @Size(min = 1, max = 100) String restaurantSlug,
            @NotNull @Size(min = 1, max = 300) String email) {
    }

    /** Completing a reset: the link's token plus the new password. */
    public record PasswordResetConfirmRequest(
            @NotNull @Size(min = 1, max = 100) String restaurantSlug,
            @NotNull @Pattern(regexp = TOKEN_PATTERN) String token,
            @NotNull @Size(min = 12, max = 128) String password) {

        @Override
        public String toString() {
            return "PasswordResetConfirmRequest[restaurantSlug=%s, token=<redacted>, password=<redacted>]"
                    .formatted(restaurantSlug);
        }
    }
}
