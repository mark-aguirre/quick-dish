package ph.quickdish.api.identity;

import java.util.Optional;

/**
 * Staff roles. {@code ADMIN} runs the restaurant, {@code MANAGER} runs the shift, {@code CASHIER} works the
 * counter and {@code KITCHEN} works the order board. A member may hold any non-empty subset and no role implies
 * another, so what a role may do is read from {@link StaffPermissions} rather than from a hierarchy. The names
 * match the database constraint on {@code staff_users.roles} and the {@code roles} claim of access tokens.
 *
 * <p>{@code DEMO} is not one of the four: it is the public read-only visitor of the demo restaurant, it holds no
 * permission that writes anything, and every unsafe HTTP method is refused for it by
 * {@code DemoReadOnlyFilter} before authorization is even consulted. It is deliberately <em>not</em> assignable
 * by a restaurant — {@link StaffDirectoryService} refuses it on invite and on a role change — so the only way a
 * {@code DEMO} account can exist is the operator-only demo-visitor route.
 */
public enum StaffRole {
    ADMIN,
    MANAGER,
    CASHIER,
    KITCHEN,
    DEMO;

    /** True when a restaurant's own administrators may grant this role to a member. */
    public boolean isAssignableByATenant() {
        return this != DEMO;
    }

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
