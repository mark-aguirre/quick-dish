package ph.quickdish.api.identity;

import static ph.quickdish.api.identity.StaffPermission.AUDIT_READ;
import static ph.quickdish.api.identity.StaffPermission.CASH_COUNT_SUBMIT;
import static ph.quickdish.api.identity.StaffPermission.CASH_DRAWER_ADJUST;
import static ph.quickdish.api.identity.StaffPermission.CASH_VARIANCE_APPROVE;
import static ph.quickdish.api.identity.StaffPermission.CATALOG_AVAILABILITY_WRITE;
import static ph.quickdish.api.identity.StaffPermission.CATALOG_READ;
import static ph.quickdish.api.identity.StaffPermission.CATALOG_WRITE;
import static ph.quickdish.api.identity.StaffPermission.CLAIM_EVIDENCE_READ;
import static ph.quickdish.api.identity.StaffPermission.DISCOUNT_CLAIM_DECIDE;
import static ph.quickdish.api.identity.StaffPermission.DISCOUNT_CLAIM_READ;
import static ph.quickdish.api.identity.StaffPermission.DSR_HANDLE;
import static ph.quickdish.api.identity.StaffPermission.KITCHEN_BOARD;
import static ph.quickdish.api.identity.StaffPermission.KITCHEN_STATION_WRITE;
import static ph.quickdish.api.identity.StaffPermission.MANAGER_OVERRIDE_GRANT;
import static ph.quickdish.api.identity.StaffPermission.OFFLINE_OPERATE;
import static ph.quickdish.api.identity.StaffPermission.OFFLINE_RESOLVE;
import static ph.quickdish.api.identity.StaffPermission.ORDERING_PAUSE;
import static ph.quickdish.api.identity.StaffPermission.ORDER_CANCEL_PAID;
import static ph.quickdish.api.identity.StaffPermission.ORDER_CANCEL_UNPAID;
import static ph.quickdish.api.identity.StaffPermission.ORDER_CREATE;
import static ph.quickdish.api.identity.StaffPermission.ORDER_READ;
import static ph.quickdish.api.identity.StaffPermission.ORDER_REFUND;
import static ph.quickdish.api.identity.StaffPermission.PAYMENT_CASH_COLLECT;
import static ph.quickdish.api.identity.StaffPermission.PAYMENT_CASH_VOID;
import static ph.quickdish.api.identity.StaffPermission.PAYMENT_CREDENTIALS_WRITE;
import static ph.quickdish.api.identity.StaffPermission.PAYMENT_READ;
import static ph.quickdish.api.identity.StaffPermission.PRINTER_READ;
import static ph.quickdish.api.identity.StaffPermission.PRINTER_WRITE;
import static ph.quickdish.api.identity.StaffPermission.PRINT_JOB_RETRY;
import static ph.quickdish.api.identity.StaffPermission.PRIVACY_WRITE;
import static ph.quickdish.api.identity.StaffPermission.PROMOTION_READ;
import static ph.quickdish.api.identity.StaffPermission.PROMOTION_WRITE;
import static ph.quickdish.api.identity.StaffPermission.RECEIPT_READ;
import static ph.quickdish.api.identity.StaffPermission.RECEIPT_REPRINT;
import static ph.quickdish.api.identity.StaffPermission.REGISTER_READ;
import static ph.quickdish.api.identity.StaffPermission.REGISTER_WRITE;
import static ph.quickdish.api.identity.StaffPermission.REPORT_EXPORT;
import static ph.quickdish.api.identity.StaffPermission.REPORT_READ;
import static ph.quickdish.api.identity.StaffPermission.SETTINGS_READ;
import static ph.quickdish.api.identity.StaffPermission.SETTINGS_TAX_WRITE;
import static ph.quickdish.api.identity.StaffPermission.SETTINGS_WRITE;
import static ph.quickdish.api.identity.StaffPermission.SHIFT_CLOSE;
import static ph.quickdish.api.identity.StaffPermission.SHIFT_OPEN;
import static ph.quickdish.api.identity.StaffPermission.SHIFT_READ_X;
import static ph.quickdish.api.identity.StaffPermission.SHIFT_READ_Z;
import static ph.quickdish.api.identity.StaffPermission.STAFF_READ;
import static ph.quickdish.api.identity.StaffPermission.STAFF_WRITE;
import static ph.quickdish.api.identity.StaffPermission.TABLE_READ;
import static ph.quickdish.api.identity.StaffPermission.TABLE_SCENE_READ;
import static ph.quickdish.api.identity.StaffPermission.TABLE_TOKEN_REGENERATE;
import static ph.quickdish.api.identity.StaffPermission.TABLE_WRITE;
import static ph.quickdish.api.identity.StaffPermission.TAB_CLOSE;
import static ph.quickdish.api.identity.StaffPermission.TAB_MOVE;
import static ph.quickdish.api.identity.StaffPermission.TAB_OPEN;
import static ph.quickdish.api.identity.StaffPermission.TAB_READ;
import static ph.quickdish.api.identity.StaffPermission.TAB_SHARE_REFUND;
import static ph.quickdish.api.identity.StaffPermission.TAB_SHARE_VOID;
import static ph.quickdish.api.identity.StaffPermission.TAB_SPLIT_CREATE;
import static ph.quickdish.api.identity.StaffPermission.TERMINAL_UNLOCK;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The role and permission matrix, compiled into the application rather than stored per restaurant: it is a product
 * decision that has to be reviewable in a diff, testable without a database, and identical in every tenant.
 * {@code staff_users.roles} stores role names only, and no table maps a role to a permission.
 *
 * <p>A role either holds a permission outright or may exercise it only with a manager standing there. The second
 * kind is {@link #OVERRIDABLE}: the endpoint rule admits the attempt so the service can answer
 * {@code override-required} and the console can prompt for a manager, which a rule that refused the request in the
 * filter chain could never do. A permission outside {@code OVERRIDABLE} can never be satisfied by a grant, which is
 * what keeps the tax identity, the payment credentials and staff access out of reach of a manager-approved cashier.
 */
public final class StaffPermissions {

    /** Every authority derived from a permission carries this prefix; {@code ROLE_} stays for role checks. */
    static final String AUTHORITY_PREFIX = "PERM_";
    /** Marks the authority that says "this role may do it, but only under a manager's grant". */
    static final String VIA_OVERRIDE_SUFFIX = "_VIA_OVERRIDE";

    /**
     * The six acts a manager may authorise on another member's behalf. Phase 1 enforces four of them; cash void
     * and drawer adjust have no endpoint until the cash and shift phases, and are declared here so the matrix,
     * the contract and the database constraint already agree.
     */
    public static final Set<StaffPermission> OVERRIDABLE = Set.of(
            ORDER_CANCEL_PAID, ORDER_REFUND, TAB_SHARE_VOID, TAB_SHARE_REFUND, PAYMENT_CASH_VOID,
            CASH_DRAWER_ADJUST);

    /**
     * Exactly what the public read-only demo visitor may reach. It is not derived from a "read" / "write" split,
     * because several of these authorize a POST — an X-read, a Z-read, a kitchen board fetch and the privacy
     * register are all written as POSTs — and several reads are refused anyway. The set is therefore declared as
     * what it is: the console areas a stranger may look at.
     *
     * <p>Deliberately absent, and the reasons:
     * <ul>
     *   <li>{@code CLAIM_EVIDENCE_READ} keeps the decrypted claim holder's name out of reach. It also closes the
     *       privacy access pack, which {@code @PreAuthorize} requires together with {@code DSR_HANDLE}, and the
     *       two claim reads that would otherwise write a {@code CLAIM_EVIDENCE_VIEWED} audit row.</li>
     *   <li>{@code TABLE_SCENE_READ} keeps a chair's live scene URL and printed QR out of reach, because the
     *       public ordering API is open to whoever holds one: a visitor who could read it could place real diner
     *       orders in the demo tenant, which is the data entry this feature forbids.</li>
     *   <li>{@code RECEIPT_REPRINT} is a write.</li>
     *   <li>{@code TERMINAL_UNLOCK} is a write as well: it spends an attempt against a member's lockout counter,
     *       and a demo session has no terminal credential to spend one on.</li>
     * </ul>
     *
     * <p>{@code DEMO_GRANTED} and {@link #DEMO_REFUSED} are declared separately rather than as a set and its
     * complement, so a permission added later belongs to neither and {@code StaffPermissionsTest} fails until
     * somebody decides which column it is in.
     */
    public static final Set<StaffPermission> DEMO_GRANTED = Set.of(
            CATALOG_READ, TABLE_READ, KITCHEN_BOARD,
            ORDER_READ, RECEIPT_READ, TAB_READ,
            PAYMENT_READ, DISCOUNT_CLAIM_READ, PROMOTION_READ,
            REPORT_READ, REPORT_EXPORT, AUDIT_READ,
            SETTINGS_READ, SHIFT_READ_X, SHIFT_READ_Z,
            STAFF_READ, DSR_HANDLE,
            // The two configuration reads of the cashier program. A drawer's name and a printer's paper width
            // are facts about the restaurant's own setup: they hold no credential and open no ordering path.
            REGISTER_READ, PRINTER_READ);

    /** Everything the demo visitor is refused. Together with {@link #DEMO_GRANTED} this partitions the enum. */
    public static final Set<StaffPermission> DEMO_REFUSED = Set.of(
            CATALOG_WRITE, CATALOG_AVAILABILITY_WRITE,
            TABLE_SCENE_READ, TABLE_WRITE, TABLE_TOKEN_REGENERATE, KITCHEN_STATION_WRITE,
            ORDER_CREATE, ORDER_CANCEL_UNPAID, ORDER_CANCEL_PAID, ORDER_REFUND, RECEIPT_REPRINT,
            TAB_OPEN, TAB_CLOSE, TAB_MOVE, TAB_SPLIT_CREATE, TAB_SHARE_VOID, TAB_SHARE_REFUND,
            PAYMENT_CASH_COLLECT, PAYMENT_CASH_VOID, DISCOUNT_CLAIM_DECIDE, CLAIM_EVIDENCE_READ,
            PROMOTION_WRITE,
            SETTINGS_WRITE, SETTINGS_TAX_WRITE, PAYMENT_CREDENTIALS_WRITE, ORDERING_PAUSE,
            STAFF_WRITE, MANAGER_OVERRIDE_GRANT,
            SHIFT_OPEN, SHIFT_CLOSE, CASH_COUNT_SUBMIT, CASH_VARIANCE_APPROVE, CASH_DRAWER_ADJUST,
            REGISTER_WRITE, TERMINAL_UNLOCK, PRINTER_WRITE, PRINT_JOB_RETRY, OFFLINE_OPERATE, OFFLINE_RESOLVE,
            PRIVACY_WRITE);

    private static final Map<StaffRole, Set<StaffPermission>> HELD = held();
    private static final Map<StaffRole, Set<StaffPermission>> VIA_OVERRIDE = viaOverride();

    private StaffPermissions() {
    }

    /** Everything this role holds outright. */
    public static Set<StaffPermission> of(StaffRole role) {
        return HELD.getOrDefault(role, Set.of());
    }

    /** Everything this role may exercise only under a manager override. */
    public static Set<StaffPermission> overridableFor(StaffRole role) {
        return VIA_OVERRIDE.getOrDefault(role, Set.of());
    }

    /**
     * Everything this set of roles holds outright, which is the union — except that {@code DEMO} is a ceiling,
     * not another role. A demo visitor may be given a second role so the console can show them the counter or
     * the kitchen experience, and the plain union would then hand them more than {@link #DEMO_GRANTED}: a
     * {@code CASHIER} holds {@code TABLE_SCENE_READ}, which {@link #DEMO_REFUSED} excludes on purpose because a
     * chair's scene URL and its printed QR are live ordering credentials. Intersecting with {@code DEMO_GRANTED}
     * keeps a visitor's reach the same whichever experience they picked.
     */
    public static Set<StaffPermission> of(Collection<StaffRole> roles) {
        Set<StaffPermission> held = EnumSet.noneOf(StaffPermission.class);
        roles.forEach(role -> held.addAll(of(role)));
        if (roles.contains(StaffRole.DEMO)) {
            held.retainAll(DEMO_GRANTED);
        }
        return held;
    }

    /**
     * The authorities a verified token's roles grant: {@code ROLE_X} for each role, {@code PERM_Y} for each
     * permission those roles hold outright, and {@code PERM_Y_VIA_OVERRIDE} for each permission they may exercise
     * only under a grant. Unknown role names contribute nothing.
     */
    public static List<String> authoritiesFor(Collection<String> roleNames) {
        Set<StaffRole> roles = EnumSet.noneOf(StaffRole.class);
        for (String name : roleNames) {
            StaffRole.parse(name).ifPresent(roles::add);
        }
        Set<StaffPermission> held = of(roles);
        Set<StaffPermission> overridable = EnumSet.noneOf(StaffPermission.class);
        if (!roles.contains(StaffRole.DEMO)) {
            // A demo visitor reaches nothing by override either: every overridable act is a write, and there is
            // no manager in a demo session to grant one.
            roles.forEach(role -> overridable.addAll(overridableFor(role)));
            overridable.removeAll(held);
        }

        List<String> authorities = new ArrayList<>(roles.size() + held.size() + overridable.size());
        roles.forEach(role -> authorities.add("ROLE_" + role.name()));
        held.forEach(permission -> authorities.add(permission.authority()));
        overridable.forEach(permission -> authorities.add(permission.overrideAuthority()));
        return List.copyOf(authorities);
    }

    /** True when any of these roles holds the permission outright. No grant is involved. */
    public static boolean holds(Collection<StaffRole> roles, StaffPermission permission) {
        return roles.stream().anyMatch(role -> of(role).contains(permission));
    }

    /** True when the permission can be satisfied by a grant at all. */
    public static boolean isOverridable(StaffPermission permission) {
        return OVERRIDABLE.contains(permission);
    }

    /**
     * The matrix itself. {@code ADMIN} is everything a restaurant can do; {@code MANAGER} is the shift lead, who
     * runs the floor but does not change the tax identity, the payment credentials, the promotions or anyone's
     * access; {@code CASHIER} is the counter; {@code KITCHEN} holds exactly the two permissions behind the board
     * it works today, so the two-tap workflow neither gains nor loses anything; {@code DEMO} is
     * {@link #DEMO_GRANTED} and nothing else.
     */
    private static Map<StaffRole, Set<StaffPermission>> held() {
        Map<StaffRole, Set<StaffPermission>> matrix = new EnumMap<>(StaffRole.class);
        matrix.put(StaffRole.ADMIN, EnumSet.allOf(StaffPermission.class));
        matrix.put(StaffRole.MANAGER, EnumSet.of(
                CATALOG_READ, CATALOG_WRITE, CATALOG_AVAILABILITY_WRITE,
                TABLE_READ, TABLE_SCENE_READ, TABLE_WRITE, TABLE_TOKEN_REGENERATE,
                KITCHEN_BOARD, KITCHEN_STATION_WRITE,
                ORDER_READ, ORDER_CREATE, ORDER_CANCEL_UNPAID, ORDER_CANCEL_PAID, ORDER_REFUND,
                RECEIPT_READ, RECEIPT_REPRINT,
                TAB_READ, TAB_OPEN, TAB_CLOSE, TAB_MOVE, TAB_SPLIT_CREATE, TAB_SHARE_VOID, TAB_SHARE_REFUND,
                PAYMENT_READ, PAYMENT_CASH_COLLECT, PAYMENT_CASH_VOID,
                DISCOUNT_CLAIM_READ, DISCOUNT_CLAIM_DECIDE, CLAIM_EVIDENCE_READ,
                PROMOTION_READ, REPORT_READ, REPORT_EXPORT, AUDIT_READ,
                SETTINGS_READ, ORDERING_PAUSE, STAFF_READ, MANAGER_OVERRIDE_GRANT,
                SHIFT_OPEN, SHIFT_CLOSE, SHIFT_READ_X, SHIFT_READ_Z,
                CASH_COUNT_SUBMIT, CASH_VARIANCE_APPROVE, CASH_DRAWER_ADJUST,
                // Everything the counter holds below, plus the three acts that change how a restaurant is set
                // up: which drawers exist, which printers they have, and what happens to an offline act the
                // server refused.
                REGISTER_READ, REGISTER_WRITE, TERMINAL_UNLOCK,
                PRINTER_READ, PRINTER_WRITE, PRINT_JOB_RETRY,
                OFFLINE_OPERATE, OFFLINE_RESOLVE));
        matrix.put(StaffRole.CASHIER, EnumSet.of(
                CATALOG_READ, TABLE_READ, TABLE_SCENE_READ,
                ORDER_READ, ORDER_CREATE, ORDER_CANCEL_UNPAID,
                RECEIPT_READ, RECEIPT_REPRINT,
                TAB_READ, TAB_OPEN, TAB_CLOSE, TAB_MOVE, TAB_SPLIT_CREATE,
                PAYMENT_READ, PAYMENT_CASH_COLLECT,
                DISCOUNT_CLAIM_READ, DISCOUNT_CLAIM_DECIDE,
                SHIFT_OPEN, SHIFT_CLOSE, SHIFT_READ_X, CASH_COUNT_SUBMIT,
                // The counter chooses a drawer, unlocks its own terminal, sees the printers it prints on, sends
                // a failed document again and keeps selling for cash when the network drops. It does not decide
                // which drawers or printers exist, and it does not settle a refused offline act.
                REGISTER_READ, TERMINAL_UNLOCK, PRINTER_READ, PRINT_JOB_RETRY, OFFLINE_OPERATE));
        matrix.put(StaffRole.KITCHEN, EnumSet.of(KITCHEN_BOARD, ORDER_READ));
        matrix.put(StaffRole.DEMO, EnumSet.copyOf(DEMO_GRANTED));
        matrix.replaceAll((role, permissions) -> Set.copyOf(permissions));
        return Map.copyOf(matrix);
    }

    /**
     * Which role may reach an overridable act with a manager's grant. Only {@code CASHIER} does: the counter takes
     * the money back with a manager standing there, and everyone else either holds the act outright or is refused
     * it outright.
     */
    private static Map<StaffRole, Set<StaffPermission>> viaOverride() {
        Map<StaffRole, Set<StaffPermission>> matrix = new EnumMap<>(StaffRole.class);
        matrix.put(StaffRole.CASHIER, Set.copyOf(OVERRIDABLE));
        return Map.copyOf(matrix);
    }

    /** Every permission that is neither held outright nor reachable by a grant is refused outright. */
    static Set<StaffPermission> refusedFor(StaffRole role) {
        Set<StaffPermission> refused = EnumSet.allOf(StaffPermission.class);
        refused.removeAll(of(role));
        refused.removeAll(overridableFor(role));
        return refused;
    }
}
