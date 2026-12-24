package ph.quickdish.api.ordering;

/**
 * Where a parked cart stands. There is no discarded state: a cart thrown away is excluded from every read, so it
 * looks exactly like one that was never held, which is the only honest answer to a counter asking for it.
 */
public enum HeldCartState {

    /** Parked and available to any terminal of the restaurant. */
    HELD,

    /**
     * A terminal has picked it up and is working it. A second terminal is refused rather than two cashiers keying
     * the same sale, which is the one thing a shared counter screen has to prevent.
     */
    RECALLED
}
