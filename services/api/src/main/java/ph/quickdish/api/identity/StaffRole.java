package ph.quickdish.api.identity;

import java.util.Optional;

/**
 * Staff roles. {@code ADMIN} manages the restaurant; {@code KITCHEN} works the order board. A user may
 * hold both, and neither implies the other, so each endpoint lists every role it accepts. The names match
 * the database constraint on {@code staff_users.roles} and the {@code roles} claim of access tokens.
 */
public enum StaffRole {
    ADMIN,
    KITCHEN;

    /** Parses a role name from a token or row; unknown names are not roles. */
    public static Optional<StaffRole> parse(String name) {
        for (StaffRole role : values()) {
            if (role.name().equals(name)) {
                return Optional.of(role);
            }
        }
        return Optional.empty();
    }
}
