package ph.quickdish.api.identity;

import java.util.Optional;

/**
 * Which console a public demo visitor is shown. The three values are a fixed server-side list rather than a role
 * set an operator can compose, so the demo-visitor route still cannot be used to mint arbitrary access: the only
 * roles any of them can produce are {@code DEMO} plus at most one of {@code CASHIER} or {@code KITCHEN}, and
 * {@link StaffPermissions#of(java.util.Collection)} clamps what such a set may read back down to
 * {@link StaffPermissions#DEMO_GRANTED}. The second role changes which areas the console offers, never what the
 * visitor may reach.
 */
public enum DemoExperience {

    /** The manager-style overview: roles {@code [DEMO]}, which is what every earlier deployment provisioned. */
    FULL(StaffRole.DEMO),

    /** The counter: roles {@code [DEMO, CASHIER]}. */
    CASHIER(StaffRole.DEMO, StaffRole.CASHIER),

    /** The order board: roles {@code [DEMO, KITCHEN]}. */
    KITCHEN(StaffRole.DEMO, StaffRole.KITCHEN);

    private final String[] roleNames;

    DemoExperience(StaffRole... roles) {
        this.roleNames = new String[roles.length];
        for (int i = 0; i < roles.length; i++) {
            this.roleNames[i] = roles[i].name();
        }
    }

    /** The role names this experience stores, as {@code staff_users.roles} holds them. */
    public String[] roleNames() {
        return roleNames.clone();
    }

    /** Parses an experience name from a request; unknown names are not experiences. */
    public static Optional<DemoExperience> parse(String name) {
        for (DemoExperience experience : values()) {
            if (experience.name().equals(name)) {
                return Optional.of(experience);
            }
        }
        return Optional.empty();
    }
}
