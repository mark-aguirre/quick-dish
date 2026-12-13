package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The status machine of a staff member, with no Spring and no database.
 *
 * <p>Every case also checks the predicate the {@code staff_users_active_has_password} check constraint states —
 * "active implies a password" — because the one way to get a row the database refuses is a transition here that
 * forgets it.
 */
class StaffUserStatusTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final String HASH = "{argon2id}$argon2id$v=19$m=19456,t=2,p=1$c2FsdA$aGFzaA";
    private static final String OTHER_HASH = "{argon2id}$argon2id$v=19$m=19456,t=2,p=1$c2FsdA$b3RoZXI";

    @Test
    void anInvitedMemberHasNoPasswordAndCannotSignIn() {
        StaffUser invited = StaffUser.invite(TENANT, " Ana@Casa.TEST ", "  Ana Reyes ", new String[] {"KITCHEN"});

        assertThat(invited.getStatus()).isEqualTo(StaffMemberStatus.INVITED);
        assertThat(invited.getPasswordHash()).isNull();
        assertThat(invited.hasPassword()).isFalse();
        assertThat(invited.isActive()).isFalse();
        assertThat(invited.getEmail()).as("one normalization for every write").isEqualTo("ana@casa.test");
        assertThat(invited.getDisplayName()).isEqualTo("Ana Reyes");
        assertThat(invited.getRoles()).containsExactly("KITCHEN");
        assertActiveImpliesPassword(invited);
    }

    @Test
    void settingAPasswordIsTheOnlyWayAnInvitedMemberBecomesActive() {
        StaffUser invited = StaffUser.invite(TENANT, "ana@casa.test", "Ana Reyes", new String[] {"ADMIN"});

        invited.setPassword(HASH);

        assertThat(invited.getStatus()).isEqualTo(StaffMemberStatus.ACTIVE);
        assertThat(invited.getPasswordHash()).isEqualTo(HASH);
        assertThat(invited.isActive()).isTrue();
        assertActiveImpliesPassword(invited);
    }

    @Test
    void aBlankOrMissingHashIsNotAPassword() {
        StaffUser invited = StaffUser.invite(TENANT, "ana@casa.test", "Ana Reyes", new String[] {"ADMIN"});

        assertThatThrownBy(() -> invited.setPassword("  ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> invited.setPassword(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> StaffUser.create(TENANT, "ana@casa.test", "Ana", "", new String[] {"ADMIN"}))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(invited.getStatus()).as("a refused password changes nothing")
                .isEqualTo(StaffMemberStatus.INVITED);
    }

    @Test
    void deactivatingKeepsThePasswordSoAReturningMemberKeepsTheOneTheyKnow() {
        StaffUser member = StaffUser.create(TENANT, "ana@casa.test", "Ana Reyes", HASH, new String[] {"ADMIN"});

        member.deactivate();

        assertThat(member.getStatus()).isEqualTo(StaffMemberStatus.DEACTIVATED);
        assertThat(member.getPasswordHash()).isEqualTo(HASH);
        assertThat(member.hasPassword()).isTrue();
        assertThat(member.isActive()).isFalse();
        assertActiveImpliesPassword(member);
    }

    @Test
    void reactivationReturnsAMemberWithAPasswordToActiveAndOneWithoutToInvited() {
        StaffUser withPassword = StaffUser.create(TENANT, "ana@casa.test", "Ana", HASH, new String[] {"ADMIN"});
        StaffUser neverSetOne = StaffUser.invite(TENANT, "ben@casa.test", "Ben", new String[] {"KITCHEN"});
        withPassword.deactivate();
        neverSetOne.deactivate();

        assertThat(withPassword.reactivate()).isEqualTo(StaffMemberStatus.ACTIVE);
        assertThat(neverSetOne.reactivate()).isEqualTo(StaffMemberStatus.INVITED);

        assertThat(withPassword.getPasswordHash()).as("their own password still works").isEqualTo(HASH);
        assertThat(neverSetOne.getPasswordHash()).isNull();
        assertActiveImpliesPassword(withPassword);
        assertActiveImpliesPassword(neverSetOne);
    }

    @Test
    void deactivationAndReactivationAreIdempotentAtTheEntityLevel() {
        StaffUser member = StaffUser.create(TENANT, "ana@casa.test", "Ana", HASH, new String[] {"ADMIN"});

        member.deactivate();
        member.deactivate();
        assertThat(member.getStatus()).isEqualTo(StaffMemberStatus.DEACTIVATED);

        assertThat(member.reactivate()).isEqualTo(StaffMemberStatus.ACTIVE);
        assertThat(member.reactivate()).isEqualTo(StaffMemberStatus.ACTIVE);
        assertActiveImpliesPassword(member);
    }

    @Test
    void aResetLinkCanActivateAnInvitedMemberWithoutAnInvitation() {
        StaffUser invited = StaffUser.invite(TENANT, "ana@casa.test", "Ana", new String[] {"KITCHEN"});

        invited.setPassword(OTHER_HASH);

        assertThat(invited.getStatus()).isEqualTo(StaffMemberStatus.ACTIVE);
        assertThat(invited.getPasswordHash()).isEqualTo(OTHER_HASH);
    }

    @Test
    void replacingRolesRejectsAnEmptySetAndCopiesWhatItIsGiven() {
        StaffUser member = StaffUser.create(TENANT, "ana@casa.test", "Ana", HASH, new String[] {"ADMIN"});
        String[] next = {"ADMIN", "KITCHEN"};

        member.replaceRoles(next);
        next[0] = "TAMPERED";

        assertThat(member.getRoles()).containsExactly("ADMIN", "KITCHEN");
        assertThatThrownBy(() -> member.replaceRoles(new String[0])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> member.replaceRoles(null)).isInstanceOf(NullPointerException.class);
        assertThat(member.getRoles()).as("a refused set leaves the held one alone")
                .containsExactly("ADMIN", "KITCHEN");
    }

    @Test
    void anInviteNeedsATenantAValidEmailANameAndAtLeastOneRole() {
        assertThatThrownBy(() -> StaffUser.invite(null, "ana@casa.test", "Ana", new String[] {"ADMIN"}))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> StaffUser.invite(TENANT, "not-an-email", "Ana", new String[] {"ADMIN"}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StaffUser.invite(TENANT, "ana@casa.test", "  ", new String[] {"ADMIN"}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StaffUser.invite(TENANT, "ana@casa.test", "Ana", new String[0]))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** The invariant the check constraint holds: nothing may be ACTIVE without a stored password. */
    private static void assertActiveImpliesPassword(StaffUser member) {
        assertThat(member.getStatus() != StaffMemberStatus.ACTIVE || member.hasPassword())
                .as("status=%s hasPassword=%s", member.getStatus(), member.hasPassword())
                .isTrue();
    }
}
