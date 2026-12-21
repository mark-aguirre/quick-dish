package ph.quickdish.api.kitchen;

/**
 * Where a station's work is acknowledged. It is configuration of the station, resolved per order line at checkout
 * and then frozen on that line, so changing it affects the next order rather than one already being cooked.
 *
 * <p>Public because {@code catalog} and {@code ordering} read a routing decision through {@link StationQuery},
 * which is the documented port for {@code kitchen_stations}.
 */
public enum StationDestination {

    /**
     * Today's behaviour, and the default of every existing station: the line appears on the one kitchen board,
     * grouped under its station name, and all of an order's lines that route here share a single ticket.
     */
    KITCHEN_BOARD,

    /** The line appears on that station's own board, with the kitchen's two-tap NEW -> PREPARING -> COMPLETED flow. */
    SEPARATE_BOARD,

    /** The line is ready the moment the order is released: no board, no ticket, nothing for a cook to tap. */
    NO_TICKET
}
