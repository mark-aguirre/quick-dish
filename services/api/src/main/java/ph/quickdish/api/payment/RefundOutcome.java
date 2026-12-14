package ph.quickdish.api.payment;

import java.util.Objects;

/**
 * What a money request did, and the refund it did it to. The three dispositions mean exactly three different
 * things, and the transport layer answers each with its own status code, because a console branches on them:
 * {@link Disposition#REPLAYED} the act already existed, {@link Disposition#DECIDED} the provider has decided (or
 * there was nothing to send), {@link Disposition#ACCEPTED} this product has not yet heard a decision.
 *
 * <p>{@code ACCEPTED} is therefore narrower than "not settled": a refund the provider accepted as pending <em>is</em>
 * a decision and the diner's money is on its way.
 */
public record RefundOutcome(Disposition disposition, OrderRefundViews.Refund refund) {

    /** What the caller should tell its own caller. */
    public enum Disposition {
        /** The caller's key already named this act, so nothing was done again. */
        REPLAYED,
        /** The act is complete: the provider decided, or there was nothing to send it. */
        DECIDED,
        /** The act is committed and no decision has been heard yet. The safety net finishes it. */
        ACCEPTED
    }

    public RefundOutcome {
        Objects.requireNonNull(disposition, "disposition");
        Objects.requireNonNull(refund, "refund");
    }
}
