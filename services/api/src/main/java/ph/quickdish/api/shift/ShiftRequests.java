package ph.quickdish.api.shift;

import java.time.LocalDate;
import java.util.UUID;

/**
 * What a console may send about the drawer and the day. Nothing here names a sales figure, a VAT amount, an
 * expected drawer total or a variance: the server computes all four, which is what makes a count a count.
 */
final class ShiftRequests {

    private ShiftRequests() {
    }

    /**
     * Which drawer is being opened and the float counted into it. The business date is the server's, in
     * Asia/Manila.
     *
     * @param registerId the drawer this trading period belongs to, or null to mean the restaurant's single live
     *        register — which is what a console written before drawers had names sends, and what a restaurant
     *        with one drawer means either way
     */
    record OpenShiftCommand(UUID clientRequestId, UUID registerId, long openingFloatCentavos) {
    }

    /**
     * Adding a drawer, or renaming or retiring one.
     *
     * @param registerId null creates a register; present renames or retires the one it names
     * @param active false retires the drawer, which a drawer with an open shift refuses
     */
    record SaveRegisterCommand(UUID clientRequestId, UUID registerId, String name, Boolean active) {
    }

    /** The counted drawer total and an optional note. It names no expected amount and no variance. */
    record CloseShiftCommand(UUID clientRequestId, long countedCentavos, String note) {
    }

    /** A manager's acknowledgement of a recorded over or short. It cannot change the figure, only approve it. */
    record ApproveVarianceCommand(UUID clientRequestId, String note) {
    }

    /**
     * One movement of physical cash into or out of the open drawer.
     *
     * @param managerOverrideToken sent only by a member who holds {@code CASH_DRAWER_ADJUST} through an override
     */
    record CashMovementCommand(UUID clientRequestId, CashMovementKind kind, long amountCentavos,
            CashMovementReason reasonCode, String note, String managerOverrideToken) {
    }

    /**
     * The request that closes a business date.
     *
     * @param businessDate the date this read closes, in Asia/Manila, or null to mean today — which is refused
     *        between midnight and 04:00, when there is no safe default
     */
    record ZReadCommand(UUID clientRequestId, LocalDate businessDate) {
    }
}
