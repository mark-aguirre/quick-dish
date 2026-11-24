package ph.quickdish.api.identity;

import java.util.List;
import java.util.UUID;

/** Who the signed-in staff member is. Never carries a password or hash. */
public record StaffProfile(UUID id, UUID restaurantId, String email, String displayName, List<String> roles) {
    public StaffProfile {
        roles = List.copyOf(roles);
    }
}
