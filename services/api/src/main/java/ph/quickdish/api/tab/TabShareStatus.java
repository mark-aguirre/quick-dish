package ph.quickdish.api.tab;

/**
 * Where one payer's part of the bill is. A share is {@link #PLANNED} until a payment session exists,
 * {@link #PAYING} while one does, and {@link #PAID} once a verified webhook settles it. {@link #VOID} is reachable
 * from the first two and never from {@link #PAID}: money that arrived is unmade by a refund, which is money rather
 * than a status.
 *
 * <p>The transition rule is enforced by a database trigger as well, in the same shape as the statutory claim's, so
 * no writer can move a share backwards.
 */
public enum TabShareStatus {
    PLANNED,
    PAYING,
    PAID,
    VOID;

    /** True while this share could still be paid, which is what a settlement or a void may act on. */
    public boolean isPayable() {
        return this == PLANNED || this == PAYING;
    }

    /** True when the move is one the share's forward-only lifecycle allows. */
    public boolean canMoveTo(TabShareStatus target) {
        if (this == target) {
            return true;
        }
        return switch (this) {
            case PLANNED -> target == PAYING || target == PAID || target == VOID;
            case PAYING -> target == PAID || target == VOID;
            case PAID, VOID -> false;
        };
    }
}
