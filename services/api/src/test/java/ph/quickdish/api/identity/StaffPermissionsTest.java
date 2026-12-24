package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static ph.quickdish.api.identity.StaffPermission.AUDIT_READ;
import static ph.quickdish.api.identity.StaffPermission.CASH_DRAWER_ADJUST;
import static ph.quickdish.api.identity.StaffPermission.CASH_VARIANCE_APPROVE;
import static ph.quickdish.api.identity.StaffPermission.CATALOG_READ;
import static ph.quickdish.api.identity.StaffPermission.CATALOG_WRITE;
import static ph.quickdish.api.identity.StaffPermission.CLAIM_EVIDENCE_READ;
import static ph.quickdish.api.identity.StaffPermission.DSR_HANDLE;
import static ph.quickdish.api.identity.StaffPermission.KITCHEN_BOARD;
import static ph.quickdish.api.identity.StaffPermission.MANAGER_OVERRIDE_GRANT;
import static ph.quickdish.api.identity.StaffPermission.ORDER_CANCEL_PAID;
import static ph.quickdish.api.identity.StaffPermission.ORDER_CANCEL_UNPAID;
import static ph.quickdish.api.identity.StaffPermission.ORDER_READ;
import static ph.quickdish.api.identity.StaffPermission.ORDER_REFUND;
import static ph.quickdish.api.identity.StaffPermission.PAYMENT_CASH_COLLECT;
import static ph.quickdish.api.identity.StaffPermission.PAYMENT_CASH_VOID;
import static ph.quickdish.api.identity.StaffPermission.PAYMENT_CREDENTIALS_WRITE;
import static ph.quickdish.api.identity.StaffPermission.PRIVACY_WRITE;
import static ph.quickdish.api.identity.StaffPermission.PROMOTION_WRITE;
import static ph.quickdish.api.identity.StaffPermission.SETTINGS_TAX_WRITE;
import static ph.quickdish.api.identity.StaffPermission.SHIFT_OPEN;
import static ph.quickdish.api.identity.StaffPermission.SHIFT_READ_X;
import static ph.quickdish.api.identity.StaffPermission.SHIFT_READ_Z;
import static ph.quickdish.api.identity.StaffPermission.STAFF_READ;
import static ph.quickdish.api.identity.StaffPermission.STAFF_WRITE;
import static ph.quickdish.api.identity.StaffPermission.TABLE_READ;
import static ph.quickdish.api.identity.StaffPermission.TABLE_SCENE_READ;
import static ph.quickdish.api.identity.StaffPermission.TAB_SHARE_REFUND;
import static ph.quickdish.api.identity.StaffPermission.TAB_SHARE_VOID;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The role and permission matrix, which is a product decision and therefore belongs in a diff and in a test rather
 * than in a table. Every claim this suite makes about who may do what rests on these sets, so they are asserted
 * directly: what each role holds outright, what a cashier may reach only with a manager standing there, and what
 * no grant can ever reach.
 */
class StaffPermissionsTest {

    @Test
    void anAdministratorHoldsEverythingTheProductCanDo() {
        assertThat(StaffPermissions.of(StaffRole.ADMIN))
                .containsExactlyInAnyOrderElementsOf(EnumSet.allOf(StaffPermission.class));
        assertThat(StaffPermissions.overridableFor(StaffRole.ADMIN))
                .as("a member who holds every act needs nobody's permission for any of them").isEmpty();
    }

    @Test
    void aManagerRunsTheFloorButChangesNeitherTheTeamNorTheRestaurantsIdentity() {
        Set<StaffPermission> manager = StaffPermissions.of(StaffRole.MANAGER);

        assertThat(manager).contains(ORDER_REFUND, ORDER_CANCEL_PAID, TAB_SHARE_VOID, TAB_SHARE_REFUND,
                PAYMENT_CASH_VOID, CASH_DRAWER_ADJUST, CASH_VARIANCE_APPROVE, MANAGER_OVERRIDE_GRANT,
                AUDIT_READ, SHIFT_READ_Z, CATALOG_WRITE);
        assertThat(manager).as("the tax identity, the credentials, the campaigns, the team and the privacy "
                        + "program are the owner's, not the shift lead's")
                .doesNotContain(SETTINGS_TAX_WRITE, PAYMENT_CREDENTIALS_WRITE, PROMOTION_WRITE, STAFF_WRITE,
                        PRIVACY_WRITE, DSR_HANDLE);
        assertThat(StaffPermissions.overridableFor(StaffRole.MANAGER))
                .as("a manager approves, so a manager is never the one approved for").isEmpty();
    }

    @Test
    void servingATableFromTheCounterIsTheCountersOwnWorkAndNoGrantCanReachIt() {
        // Opening a tab starts a bill and preparing its split freezes what each share owes, so each is a
        // permission of its own rather than part of reading the tab.
        for (StaffRole role : List.of(StaffRole.ADMIN, StaffRole.MANAGER, StaffRole.CASHIER)) {
            assertThat(StaffPermissions.of(role)).as(role.name())
                    .contains(StaffPermission.TAB_OPEN, StaffPermission.TAB_SPLIT_CREATE,
                            StaffPermission.ORDER_CREATE);
        }
        for (StaffRole role : List.of(StaffRole.KITCHEN, StaffRole.DEMO)) {
            assertThat(StaffPermissions.of(role)).as(role.name())
                    .doesNotContain(StaffPermission.TAB_OPEN, StaffPermission.TAB_SPLIT_CREATE);
        }
        assertThat(StaffPermissions.DEMO_REFUSED)
                .contains(StaffPermission.TAB_OPEN, StaffPermission.TAB_SPLIT_CREATE);
        // Neither is overridable: a manager cannot hand these to somebody the matrix refuses them to, because
        // the three roles that may serve a table already hold both outright.
        assertThat(StaffPermissions.isOverridable(StaffPermission.TAB_OPEN)).isFalse();
        assertThat(StaffPermissions.isOverridable(StaffPermission.TAB_SPLIT_CREATE)).isFalse();
    }

    @Test
    void aCashierWorksTheCounterAndTakesMoneyBackOnlyUnderAManagersGrant() {
        Set<StaffPermission> cashier = StaffPermissions.of(StaffRole.CASHIER);

        assertThat(cashier).contains(CATALOG_READ, ORDER_READ, ORDER_CANCEL_UNPAID, PAYMENT_CASH_COLLECT,
                SHIFT_OPEN, SHIFT_READ_X);
        assertThat(cashier).as("unmaking money, closing a day and seeing the trail are not the counter's")
                .doesNotContain(ORDER_REFUND, ORDER_CANCEL_PAID, PAYMENT_CASH_VOID, TAB_SHARE_VOID,
                        TAB_SHARE_REFUND, CASH_DRAWER_ADJUST, SHIFT_READ_Z, AUDIT_READ, CLAIM_EVIDENCE_READ);
        assertThat(StaffPermissions.overridableFor(StaffRole.CASHIER))
                .containsExactlyInAnyOrderElementsOf(StaffPermissions.OVERRIDABLE);
    }

    @Test
    void theKitchenHoldsExactlyTheBoardItWorksToday() {
        assertThat(StaffPermissions.of(StaffRole.KITCHEN)).containsExactlyInAnyOrder(KITCHEN_BOARD, ORDER_READ);
        assertThat(StaffPermissions.overridableFor(StaffRole.KITCHEN)).isEmpty();
    }

    @Test
    void theDemoVisitorHoldsWhatTheDemoColumnSaysAndNothingElse() {
        Set<StaffPermission> demo = StaffPermissions.of(StaffRole.DEMO);

        assertThat(demo).containsExactlyInAnyOrderElementsOf(StaffPermissions.DEMO_GRANTED);
        assertThat(demo).as("a public visitor writes nothing and unseals nothing")
                .doesNotContain(CATALOG_WRITE, ORDER_REFUND, PAYMENT_CASH_COLLECT, STAFF_WRITE, SETTINGS_TAX_WRITE,
                        PAYMENT_CREDENTIALS_WRITE, PROMOTION_WRITE, PRIVACY_WRITE, CLAIM_EVIDENCE_READ,
                        TABLE_SCENE_READ);
        assertThat(demo).as("but every console area the sidebar offers is readable")
                .contains(CATALOG_READ, ORDER_READ, KITCHEN_BOARD, AUDIT_READ, DSR_HANDLE, STAFF_READ, SHIFT_READ_Z);
        assertThat(StaffPermissions.overridableFor(StaffRole.DEMO))
                .as("no manager grant can widen a role nobody in the restaurant can assign").isEmpty();
        assertThat(StaffRole.DEMO.isAssignableByATenant()).isFalse();
    }

    @Test
    void theTwoDemoColumnsPartitionEveryPermissionSoANewOneHasToBeClassified() {
        Set<StaffPermission> union = EnumSet.copyOf(StaffPermissions.DEMO_GRANTED);
        union.addAll(StaffPermissions.DEMO_REFUSED);

        assertThat(union).containsExactlyInAnyOrderElementsOf(EnumSet.allOf(StaffPermission.class));
        assertThat(EnumSet.copyOf(StaffPermissions.DEMO_GRANTED)
                .removeAll(StaffPermissions.DEMO_REFUSED))
                .as("no permission is both granted to and refused the demo visitor").isFalse();
    }

    @Test
    void readingAChairsSceneUrlIsTheCountersOwnPermissionAndNotEveryTableReaders() {
        // Whoever holds a scene token can order on the public API with no staff token at all, so the reads that
        // disclose one are split out of TABLE_READ. Every role that read them before still does.
        for (StaffRole role : List.of(StaffRole.ADMIN, StaffRole.MANAGER, StaffRole.CASHIER)) {
            assertThat(StaffPermissions.of(role)).as(role.name()).contains(TABLE_SCENE_READ);
        }
        assertThat(StaffPermissions.of(StaffRole.KITCHEN)).doesNotContain(TABLE_SCENE_READ, TABLE_READ);
        assertThat(StaffPermissions.of(StaffRole.DEMO)).contains(TABLE_READ).doesNotContain(TABLE_SCENE_READ);
        assertThat(StaffPermissions.isOverridable(TABLE_SCENE_READ)).isFalse();
    }

    @Test
    void onlySixActsCanEverBeSatisfiedByAGrant() {
        assertThat(StaffPermissions.OVERRIDABLE).containsExactlyInAnyOrder(ORDER_CANCEL_PAID, ORDER_REFUND,
                TAB_SHARE_VOID, TAB_SHARE_REFUND, PAYMENT_CASH_VOID, CASH_DRAWER_ADJUST);
        for (StaffPermission permission : StaffPermission.values()) {
            assertThat(StaffPermissions.isOverridable(permission)).as(permission.name())
                    .isEqualTo(StaffPermissions.OVERRIDABLE.contains(permission));
        }
        assertThat(StaffPermissions.isOverridable(SETTINGS_TAX_WRITE))
                .as("no manager can hand a cashier the restaurant's tax identity").isFalse();
        assertThat(StaffPermissions.isOverridable(STAFF_WRITE)).isFalse();
        assertThat(StaffPermissions.isOverridable(PAYMENT_CREDENTIALS_WRITE)).isFalse();
    }

    @Test
    void aDemoVisitorWhoAlsoWorksAStationStillReachesOnlyTheDemoColumn() {
        // The console offers a station visitor the counter or the kitchen launcher, which it does by giving the
        // account that station's role. The union would then widen what the visitor may read - a cashier holds
        // TABLE_SCENE_READ, which is a live ordering credential - so DEMO is a ceiling, not another role.
        for (StaffRole station : List.of(StaffRole.CASHIER, StaffRole.KITCHEN)) {
            Set<StaffPermission> held = StaffPermissions.of(List.of(StaffRole.DEMO, station));

            assertThat(held).as(station.name()).containsExactlyInAnyOrderElementsOf(StaffPermissions.DEMO_GRANTED);
            assertThat(held).as("DEMO + " + station.name() + " reads no credential and writes nothing")
                    .doesNotContain(TABLE_SCENE_READ, CATALOG_WRITE, ORDER_CANCEL_UNPAID, PAYMENT_CASH_COLLECT,
                            SHIFT_OPEN);
            assertThat(StaffPermissions.holds(List.of(StaffRole.DEMO, station), TABLE_SCENE_READ))
                    .as("holds() answers per role, so the clamp is what the endpoint rules must consult")
                    .isEqualTo(station == StaffRole.CASHIER);
        }
    }

    @Test
    void aStationDemoTokenCarriesBothRolesAndNotOneOverridableAct() {
        List<String> authorities = StaffPermissions.authoritiesFor(List.of("DEMO", "CASHIER"));

        assertThat(authorities).contains("ROLE_DEMO", "ROLE_CASHIER", "PERM_ORDER_READ", "PERM_KITCHEN_BOARD")
                .doesNotContain("PERM_TABLE_SCENE_READ", "PERM_PAYMENT_CASH_COLLECT");
        assertThat(authorities).as("there is no manager in a demo session to grant an act, and every "
                        + "overridable act is a write")
                .noneMatch(authority -> authority.endsWith("_VIA_OVERRIDE"));
        assertThat(authorities).hasSize(2 + StaffPermissions.DEMO_GRANTED.size());
        assertThat(StaffPermissions.authoritiesFor(List.of("DEMO", "KITCHEN")))
                .hasSize(2 + StaffPermissions.DEMO_GRANTED.size());
    }

    @Test
    void theClampAppliesToTheDemoRoleAloneAndLeavesARealCashierUntouched() {
        assertThat(StaffPermissions.of(List.of(StaffRole.CASHIER)))
                .containsExactlyInAnyOrderElementsOf(StaffPermissions.of(StaffRole.CASHIER))
                .contains(TABLE_SCENE_READ, PAYMENT_CASH_COLLECT);
        assertThat(StaffPermissions.of(List.of(StaffRole.CASHIER, StaffRole.KITCHEN))).contains(TABLE_SCENE_READ,
                KITCHEN_BOARD);
        assertThat(StaffPermissions.authoritiesFor(List.of("CASHIER")))
                .contains("PERM_ORDER_REFUND_VIA_OVERRIDE", "PERM_TABLE_SCENE_READ");
        for (StaffRole role : List.of(StaffRole.ADMIN, StaffRole.MANAGER, StaffRole.CASHIER, StaffRole.KITCHEN)) {
            assertThat(StaffPermissions.of(List.of(role))).as(role.name())
                    .containsExactlyInAnyOrderElementsOf(StaffPermissions.of(role));
        }
    }

    @Test
    void aMemberWithTwoRolesHoldsTheUnionBecauseNoRoleTakesAnythingAway() {
        Set<StaffPermission> both = StaffPermissions.of(List.of(StaffRole.KITCHEN, StaffRole.CASHIER));

        assertThat(both).containsAll(StaffPermissions.of(StaffRole.KITCHEN))
                .containsAll(StaffPermissions.of(StaffRole.CASHIER))
                .contains(KITCHEN_BOARD, PAYMENT_CASH_COLLECT);
        assertThat(StaffPermissions.of(List.of())).isEmpty();
    }

    @Test
    void aTokensAuthoritiesAreItsRolesItsPermissionsAndTheActsAManagerCouldUnlock() {
        List<String> cashier = StaffPermissions.authoritiesFor(List.of("CASHIER"));

        assertThat(cashier).contains("ROLE_CASHIER", "PERM_PAYMENT_CASH_COLLECT", "PERM_ORDER_REFUND_VIA_OVERRIDE")
                .doesNotContain("PERM_ORDER_REFUND", "ROLE_ADMIN", "PERM_AUDIT_READ");
        assertThat(cashier).hasSize(1 + StaffPermissions.of(StaffRole.CASHIER).size()
                + StaffPermissions.OVERRIDABLE.size());
    }

    @Test
    void aRoleThatHoldsAnActOutrightIsNeverAlsoOfferedItByOverride() {
        List<String> manager = StaffPermissions.authoritiesFor(List.of("MANAGER"));

        assertThat(manager).contains("PERM_ORDER_REFUND").doesNotContain("PERM_ORDER_REFUND_VIA_OVERRIDE");
        // A member who is both: the held authority wins and the override authority is not issued at all, so the
        // service never has to decide which of two authorities a caller presented.
        List<String> both = StaffPermissions.authoritiesFor(List.of("CASHIER", "MANAGER"));
        assertThat(both).contains("PERM_ORDER_REFUND", "ROLE_CASHIER", "ROLE_MANAGER")
                .doesNotContain("PERM_ORDER_REFUND_VIA_OVERRIDE");
    }

    @Test
    void anUnknownRoleNameInATokenContributesNothingRatherThanFailing() {
        assertThat(StaffPermissions.authoritiesFor(List.of("WAITER", "OWNER"))).isEmpty();
        assertThat(StaffPermissions.authoritiesFor(List.of("admin")))
                .as("role names are compared exactly, as they are stored").isEmpty();
        assertThat(StaffPermissions.authoritiesFor(List.of("WAITER", "KITCHEN")))
                .containsExactlyInAnyOrder("ROLE_KITCHEN", "PERM_KITCHEN_BOARD", "PERM_ORDER_READ");
    }

    @Test
    void holdsAnswersForARoleSetWithoutAGrantBeingInvolved() {
        assertThat(StaffPermissions.holds(List.of(StaffRole.CASHIER), PAYMENT_CASH_COLLECT)).isTrue();
        assertThat(StaffPermissions.holds(List.of(StaffRole.CASHIER), ORDER_REFUND))
                .as("an act a cashier may only reach under a grant is not one they hold").isFalse();
        assertThat(StaffPermissions.holds(List.of(StaffRole.CASHIER, StaffRole.MANAGER), ORDER_REFUND)).isTrue();
        assertThat(StaffPermissions.holds(List.of(), ORDER_READ)).isFalse();
    }

    @Test
    void everyPermissionIsEitherHeldReachableByAGrantOrRefusedOutright() {
        for (StaffRole role : StaffRole.values()) {
            Set<StaffPermission> held = StaffPermissions.of(role);
            Set<StaffPermission> viaGrant = StaffPermissions.overridableFor(role);
            Set<StaffPermission> refused = StaffPermissions.refusedFor(role);

            assertThat(EnumSet.copyOf(held).removeAll(viaGrant)).as(role.name() + " holds and is granted")
                    .isFalse();
            assertThat(EnumSet.copyOf(refused).removeAll(held)).as(role.name() + " refused and held").isFalse();
            assertThat(EnumSet.copyOf(refused).removeAll(viaGrant)).as(role.name() + " refused and granted")
                    .isFalse();
            assertThat(held.size() + viaGrant.size() + refused.size()).as(role.name())
                    .isEqualTo(StaffPermission.values().length);
        }
    }

    @Test
    void anAuthorityNamesItsPermissionAndNeverCollidesWithARoleCheck() {
        assertThat(ORDER_REFUND.authority()).isEqualTo("PERM_ORDER_REFUND");
        assertThat(ORDER_REFUND.overrideAuthority()).isEqualTo("PERM_ORDER_REFUND_VIA_OVERRIDE");
        assertThat(StaffPermission.parse("ORDER_REFUND")).contains(ORDER_REFUND);
        assertThat(StaffPermission.parse("PERM_ORDER_REFUND")).isEmpty();
        assertThat(StaffPermission.parse("order_refund")).isEmpty();
        for (StaffPermission permission : StaffPermission.values()) {
            assertThat(permission.authority()).as(permission.name()).doesNotStartWith("ROLE_");
        }
    }
}
