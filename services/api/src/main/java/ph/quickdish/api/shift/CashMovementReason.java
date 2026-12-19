package ph.quickdish.api.shift;

import java.util.Optional;

/**
 * Why cash moved into or out of the drawer. The list is fixed, mirroring the order action reasons, so a drawer
 * record can be read a year later without parsing prose.
 */
public enum CashMovementReason {

    /** Money taken to the bank. */
    BANK_DEPOSIT,

    /** A small expense paid from the till. */
    PETTY_CASH,

    /** A supplier paid at the door. */
    SUPPLIER_PAYMENT,

    /** More float put in, mid-shift. */
    FLOAT_TOP_UP,

    /**
     * The reversal of a mistaken movement. A movement is append-only, so a mistake is corrected by its opposite
     * rather than by an edit.
     */
    CORRECTION,

    /** Anything else, which must carry a note. */
    OTHER;

    /** Parses what a request named; anything else is not a reason. */
    public static Optional<CashMovementReason> parse(String name) {
        for (CashMovementReason reason : values()) {
            if (reason.name().equals(name)) {
                return Optional.of(reason);
            }
        }
        return Optional.empty();
    }

    /** Whether this reason is meaningless without a note. */
    boolean requiresNote() {
        return this == OTHER;
    }
}
