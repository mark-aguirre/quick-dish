package ph.quickdish.api.identity;

import java.util.Optional;

/**
 * Staff roles. {@code ADMIN} runs the restaurant, {@code MANAGER} runs the shift, {@code CASHIER} works the
 * counter and {@code KITCHEN} works the order board. A member may hold any non-empty subset and no role implies
 * another, so what a role may do is read from {@link StaffPermissions} rather than from a hierarchy. The names
 * match the database constraint on {@code staff_users.roles} and the {@code roles} claim of access tokens.
 */
public enum StaffRole {
    ADMIN,
    MANAGER,
    CASHIER,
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
