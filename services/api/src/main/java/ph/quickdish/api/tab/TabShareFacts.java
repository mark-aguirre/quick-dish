package ph.quickdish.api.tab;

import java.util.UUID;

/**
 * One share as the money features see it. It is the whole of what {@code payment}, {@code discount} and
 * {@code receipt} may read of a tab, which is why the entities and repositories of this feature stay
 * package-private.
 *
 * <p>It deliberately carries no tab token and no claim holder's name, so nothing a reader of this port receives can
 * leak either. {@code paymentReference} is the restaurant's own reference, not a provider identifier, and is not a
 * secret.
 *
 * @param tabNumber the tab's number for the restaurant's day, which the provider line and the receipt print
 * @param shareIndex the share's place in its plan, counted from zero
 * @param calculationSnapshotId the charge calculation this share was priced under, which its receipt prints and
 *        its refunds are an amount remainder of
 * @param claimId the statutory claim this share made, or null
 */
public record TabShareFacts(
        UUID shareId,
        UUID tabId,
        int tabNumber,
        int shareIndex,
        String label,
        String chairLabel,
        String paymentReference,
        TabShareStatus status,
        UUID calculationSnapshotId,
        UUID claimId,
        long grossCentavos,
        long merchantDiscountCentavos,
        long payableCentavos,
        long serviceChargeCentavos,
        long amountDueCentavos) {

    /** The single aggregate line the provider is sent for this share, which names the bill and not the dishes. */
    public String providerLineName() {
        return "QuickDish tab " + tabNumber + " share " + (shareIndex + 1);
    }
}
