package ph.quickdish.api.shift;

import java.util.Objects;
import java.util.UUID;

/**
 * The open shift a cash write belongs to. It is the one type this feature publishes, and it exists so that a cash
 * row with no drawer behind it is unrepresentable: the two store-level writes every cash path goes through take one
 * of these, so a missed shift is a compile error rather than a row nobody can reconcile.
 */
public record ShiftRef(UUID shiftId) {

    public ShiftRef {
        Objects.requireNonNull(shiftId, "shiftId");
    }
}
