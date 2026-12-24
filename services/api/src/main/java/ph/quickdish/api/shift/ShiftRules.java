package ph.quickdish.api.shift;

import java.time.LocalDate;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The refusals of the drawer and the day close, each with the stable problem code a client branches on. No message
 * names what the drawer holds, what a sale was worth, or anything of another restaurant.
 */
final class ShiftRules {

    private ShiftRules() {
    }

    /** A shift of another restaurant, and an unknown id, look exactly alike. */
    static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
    }

    /** One drawer per restaurant: a second open names who opened the live one and when. */
    static ApiProblemException shiftAlreadyOpen(String openedByName) {
        return new ApiProblemException(HttpStatus.CONFLICT,
                openedByName == null
                        ? "A shift is already open. Close it before opening another."
                        : "A shift opened by " + openedByName + " is still open. Close it before opening another.",
                "shift-already-open");
    }

    /** Cash can only move through an open drawer, which is the gap this whole feature exists to close. */
    static ApiProblemException shiftNotOpen(String message) {
        return new ApiProblemException(HttpStatus.CONFLICT, message, "shift-not-open");
    }

    /** A retired drawer takes no shift, no cash and no printer. It is kept only because it named past money. */
    /**
     * Several drawers are trading and the request named none, so there is no way to tell which till the money
     * went into. It is refused rather than guessed: attributing cash to the wrong drawer is a count that will not
     * balance at the end of the shift, found hours later by the person holding the money.
     */
    static ApiProblemException registerRequired() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "More than one register is open, so this terminal has to say which drawer the money went into.",
                "register-required");
    }

    static ApiProblemException registerNotActive() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This register has been retired. Choose one that is still in use.", "register-not-active");
    }

    /**
     * A name another drawer already holds, retired ones included: the name of a retired register stays reserved,
     * because reusing it would make two different drawers read as one on a report.
     */
    static ApiProblemException registerNameTaken() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "Another register already has that name. Choose a different one.", "register-name-taken");
    }

    /** A drawer that is still trading has not been counted, so retiring it would strand its money. */
    static ApiProblemException registerHasOpenShift() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "A shift is open on this register. Count the drawer and close it before retiring the register.",
                "register-has-open-shift");
    }

    /** The most drawers one restaurant may hold. The bound exists so a typo cannot fill the chooser. */
    static ApiProblemException registerLimitReached(int limit) {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This restaurant already has " + limit + " registers. Retire one before adding another.",
                "register-limit-reached");
    }

    /** A register's name has to be a name: present, short enough and free of control characters. */
    static ApiProblemException registerNameInvalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message, "register-name-invalid");
    }

    /** A Z-read states what a counted drawer held, so every shift has to be closed first. */
    static ApiProblemException shiftOpen() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "A shift is still open. Count the drawer and close it before taking the Z-read.", "shift-open");
    }

    /** A close, or an approval, of something that is not a shift waiting for it. */
    static ApiProblemException shiftNotClosable(String message) {
        return new ApiProblemException(HttpStatus.CONFLICT, message, "shift-not-closable");
    }

    /** There is nothing to approve: no variance, a variance within tolerance, or one already approved. */
    static ApiProblemException varianceNotPending() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This shift has no variance waiting for approval.", "variance-not-pending");
    }

    /** The day is filed: no shift may be opened for it, and no second Z-read may be taken of it. */
    static ApiProblemException businessDayLocked(String message) {
        return new ApiProblemException(HttpStatus.CONFLICT, message, "business-day-locked");
    }

    /** The date a Z-read would close is not one this read may name. */
    static ApiProblemException businessDateInvalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message, "business-date-invalid");
    }

    /**
     * Between midnight and the start of the business day there is no safe default: the read is refused until the
     * manager states which of the two dates it closes, and both are named so stating one is a single tap.
     */
    static ApiProblemException businessDateRequired(LocalDate yesterday, LocalDate today) {
        return businessDateInvalid("State the business date this read closes: " + yesterday + " (yesterday) or "
                + today + " (today).");
    }

    /** An amount outside the bounds the drawer accepts. The message names the bound, never the drawer's total. */
    static ApiProblemException cashCountInvalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message, "cash-count-invalid");
    }

    /**
     * The drawer still has acts a terminal took offline and has not replayed. Counting it, or filing the day,
     * would state a figure that is missing money the till already has, so both are refused until the terminal
     * syncs. The count is named so the cashier knows what they are waiting for.
     */
    static ApiProblemException offlineCommandsUnsynced(long unsyncedCount) {
        return new ApiProblemException(HttpStatus.CONFLICT,
                unsyncedCount == 1
                        ? "One act taken offline has not been synced yet. Reconnect the terminal and sync it first."
                        : unsyncedCount + " acts taken offline have not been synced yet. Reconnect the terminal "
                                + "and sync them first.",
                "offline-commands-unsynced");
    }

    /** The request key already recorded something else, so it cannot answer for this. */
    static ApiProblemException requestKeyReused() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This request key was already used for a different act.", "request-key-reused");
    }
}
