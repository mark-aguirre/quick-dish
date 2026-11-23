package ph.quickdish.api.identity;

import java.util.List;
import java.util.UUID;

/** Read model of a staff member that other features may use. It never carries a password or hash. */
public record StaffAccount(UUID id, String email, String displayName, List<String> roles) {

    public StaffAccount {
        roles = List.copyOf(roles);
    }

    static StaffAccount from(StaffUser user) {
        return new StaffAccount(user.getId(), user.getEmail(), user.getDisplayName(), List.of(user.getRoles()));
    }
}