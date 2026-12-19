package ph.quickdish.api.shift;

import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The one type this feature publishes to the rest of the application: which drawer a cash write belongs to.
 *
 * <p>Cash with no shift is cash nobody counted, which is the gap the shift feature exists to close, so every cash
 * tender, cash refund and drawer movement requires an open shift and is refused without one. Provider payments and
 * provider refunds never are: a webhook settling a GCash payment at 03:00 has no drawer to belong to, and refusing
 * it to protect a report would lose a sale the customer already paid for.
 *
 * <p>{@link #requireOpen} takes the open shift's row lock and holds it until the caller's transaction ends, which
 * is what makes the drawer serialisable: a close updates that same row, so a tender that observed the shift open
 * has committed before the close can, and the Z-read's gate then sees a closed shift. No tender can straddle a
 * count or a cutoff.
 */
@Service
public class OpenShiftLookup {

    private static final Logger LOG = LoggerFactory.getLogger(OpenShiftLookup.class);

    private final ShiftRepository shifts;

    OpenShiftLookup(ShiftRepository shifts) {
        this.shifts = shifts;
    }

    /**
     * The restaurant's open shift, locked for the rest of the caller's transaction. It must be called inside the
     * transaction that writes the cash, so the lock covers the write.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409 shift-not-open} when no shift is open
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ShiftRef requireOpen(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        return shifts.lockOpenByRestaurantId(tenant.value())
                .map(shift -> new ShiftRef(shift.getId()))
                .orElseThrow(() -> {
                    LOG.info("Cash refused: no shift is open");
                    return ShiftRules.shiftNotOpen("Open a shift before taking or returning cash.");
                });
    }

    /** The restaurant's open shift, or empty when none is open. A read: it takes no lock and writes nothing. */
    @Transactional(readOnly = true)
    public Optional<ShiftRef> findOpen(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        return shifts.findByRestaurantIdAndStatus(tenant.value(), ShiftStatus.OPEN)
                .map(shift -> new ShiftRef(shift.getId()));
    }
}
