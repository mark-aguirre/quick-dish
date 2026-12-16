package ph.quickdish.api.tab;

import ph.quickdish.api.catalog.TaxTreatment;
import java.util.UUID;

/**
 * One frozen allocation row as the money features see it: which part of which round's line a share pays for, in
 * the shape a statutory calculation line already has.
 *
 * @param quantity whole units for an items or seats split, and null for a whole-bill or even portion, where a unit
 *        count would be a fraction. A null quantity is also what makes a line refund impossible for that share.
 */
public record TabShareLine(
        UUID orderId,
        UUID orderItemId,
        Integer quantity,
        long grossCentavos,
        long merchantDiscountCentavos,
        TaxTreatment taxTreatment,
        boolean statutoryDiscountEligible) {

    /** What the statutory layer works from: the share's part of the line less the promotion it kept. */
    public long netCentavos() {
        return Math.subtractExact(grossCentavos, merchantDiscountCentavos);
    }
}
