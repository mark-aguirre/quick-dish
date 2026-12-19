package ph.quickdish.api.discount;

/**
 * How a claimant's acknowledgement of the privacy notice was given.
 *
 * <p>The channel is derived from the order, never taken from the request body, and that is what makes a diner's own
 * tick tellable from a counter attestation: a browser cannot claim to be a counter and a counter cannot claim to be
 * a browser.
 */
public enum ClaimConsentChannel {

    /** The diner ticked the box on their own phone. It names no staff member, because none was involved. */
    DINER_DEVICE,

    /**
     * A cashier attesting that they showed the notice to the person whose card they were already checking. It
     * always names the cashier: an attestation names the person who made it.
     */
    COUNTER_STAFF,

    /**
     * A claim taken before this restaurant's consent cutoff. It is never acknowledged — nobody was asked — and it
     * is what makes the pre-program history countable rather than invisible.
     */
    LEGACY_PRE_CONSENT;

    /** Whether a row of this channel records a real acknowledgement. */
    public boolean acknowledged() {
        return this != LEGACY_PRE_CONSENT;
    }
}
