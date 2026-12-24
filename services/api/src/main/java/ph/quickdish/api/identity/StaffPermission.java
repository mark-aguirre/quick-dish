package ph.quickdish.api.identity;

import java.util.Optional;

/**
 * One thing a staff member may be allowed to do. Endpoints and service methods are guarded by a permission, never
 * by a role name, so moving a capability between roles is one edit in {@link StaffPermissions} instead of a search
 * through forty security expressions.
 *
 * <p>The whole matrix is declared in {@link StaffPermissions}, including the permissions whose endpoints arrive in
 * a later phase: cash handling and staff-entered orders, then shifts and the business day, then the Data Privacy
 * Act program. A permission defined here with no endpoint yet costs nothing and keeps the matrix one document.
 */
public enum StaffPermission {

    // ------------------------------------------------------------------------------------------------- catalog
    CATALOG_READ,
    CATALOG_WRITE,
    CATALOG_AVAILABILITY_WRITE,

    // -------------------------------------------------------------------------------------- tables and stations
    TABLE_READ,
    /**
     * Reading a chair's live scene URL or its printed QR code. It is split out of {@code TABLE_READ} because
     * those two reads hand the caller a working ordering credential: the public ordering API is open to anyone
     * who holds a scene token, so a role that can read the code can place diner orders in that restaurant. Every
     * role that reads tables at the counter or on the floor holds it; the read-only demo visitor does not.
     */
    TABLE_SCENE_READ,
    TABLE_WRITE,
    TABLE_TOKEN_REGENERATE,
    KITCHEN_BOARD,
    KITCHEN_STATION_WRITE,

    // -------------------------------------------------------------------------------------- orders and receipts
    ORDER_READ,
    ORDER_CREATE,
    ORDER_CANCEL_UNPAID,
    ORDER_CANCEL_PAID,
    ORDER_REFUND,
    RECEIPT_READ,
    RECEIPT_REPRINT,

    // -------------------------------------------------------------------------------------------------- tabs
    TAB_READ,
    /**
     * Opening a table's tab from the console, or joining the one it already has. It is split out of
     * {@code TAB_READ} because it starts a bill, and it is not {@code ORDER_CREATE} because a tab with no round
     * on it charges nobody anything: the two are granted to the same three roles and refused to the same two.
     */
    TAB_OPEN,
    TAB_CLOSE,
    TAB_MOVE,
    /**
     * Preparing a tab's split plan at the counter. It freezes what every share owes, which is the act that turns
     * a running bill into money a diner is asked for, so it is a permission of its own rather than part of
     * reading the tab.
     */
    TAB_SPLIT_CREATE,
    TAB_SHARE_VOID,
    TAB_SHARE_REFUND,

    // ---------------------------------------------------------------------------------- payments and discounts
    PAYMENT_READ,
    PAYMENT_CASH_COLLECT,
    PAYMENT_CASH_VOID,
    DISCOUNT_CLAIM_READ,
    DISCOUNT_CLAIM_DECIDE,
    CLAIM_EVIDENCE_READ,

    // ------------------------------------------------------------------------------- promotions and reporting
    PROMOTION_READ,
    PROMOTION_WRITE,
    REPORT_READ,
    REPORT_EXPORT,
    AUDIT_READ,

    // ------------------------------------------------------------------------------------------------ settings
    SETTINGS_READ,
    SETTINGS_WRITE,
    SETTINGS_TAX_WRITE,
    PAYMENT_CREDENTIALS_WRITE,
    ORDERING_PAUSE,

    // --------------------------------------------------------------------------------------------------- staff
    STAFF_READ,
    STAFF_WRITE,
    MANAGER_OVERRIDE_GRANT,

    // ----------------------------------------------------------------------------- shift and drawer (phase 3)
    SHIFT_OPEN,
    SHIFT_CLOSE,
    SHIFT_READ_X,
    SHIFT_READ_Z,
    CASH_COUNT_SUBMIT,
    CASH_VARIANCE_APPROVE,
    CASH_DRAWER_ADJUST,

    // ------------------------------------------------------------------ registers and terminals (phase 5)
    /** Reading the restaurant's named drawers, which every role that opens a shift has to do to choose one. */
    REGISTER_READ,
    /** Adding, renaming or retiring a drawer. It changes where money is attributed, so the counter does not hold it. */
    REGISTER_WRITE,
    /**
     * Reopening a locked terminal with a PIN or badge code. It is held by the counter because it identifies nobody
     * new: the session already names the member, and unlocking widens no permission and grants no role.
     */
    TERMINAL_UNLOCK,
    /** Reading which printers a register has, which the receipt and ticket paths need before they queue anything. */
    PRINTER_READ,
    /** Pairing, repairing or retiring a printer, which is a configuration act rather than a counter act. */
    PRINTER_WRITE,
    /** Sending a failed document to the printer again. It produces no new document and no new number. */
    PRINT_JOB_RETRY,
    /** Trading from a stored catalog while the network is down, and queueing the cash-only acts that allows. */
    OFFLINE_OPERATE,
    /** Deciding what happens to a queued act the server refused, which is a correction of a sale and not a sale. */
    OFFLINE_RESOLVE,

    // -------------------------------------------------------------------------------------- privacy (phase 4)
    PRIVACY_WRITE,
    DSR_HANDLE;

    /** The authority an endpoint rule names when the caller must hold this permission outright. */
    public String authority() {
        return StaffPermissions.AUTHORITY_PREFIX + name();
    }

    /** The authority an endpoint rule names when the caller may exercise this only under a manager override. */
    public String overrideAuthority() {
        return StaffPermissions.AUTHORITY_PREFIX + name() + StaffPermissions.VIA_OVERRIDE_SUFFIX;
    }

    /** Parses a permission name from a request or a grant row; unknown names are not permissions. */
    public static Optional<StaffPermission> parse(String name) {
        for (StaffPermission permission : values()) {
            if (permission.name().equals(name)) {
                return Optional.of(permission);
            }
        }
        return Optional.empty();
    }
}
