package ph.quickdish.api.shift;

import java.util.Optional;

/**
 * Which way physical cash moved. The direction is the kind, never the sign of the amount: a signed amount would
 * let one movement contradict itself, and the database bounds the amount above zero because of it.
 */
public enum CashMovementKind {

    /** Money put into the drawer. */
    PAID_IN,

    /** Money taken out of it. */
    PAID_OUT;

    /** Parses what a request named; anything else is not a kind. */
    public static Optional<CashMovementKind> parse(String name) {
        for (CashMovementKind kind : values()) {
            if (kind.name().equals(name)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }

    /** What this movement does to the drawer: {@code +1} in, {@code -1} out. */
    int direction() {
        return this == PAID_IN ? 1 : -1;
    }
}
