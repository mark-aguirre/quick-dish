package ph.quickdish.api.ordering;

import java.util.Optional;

/**
 * Where an order came from. It is fixed when the order is created and never changes afterwards, because the
 * reports, the kitchen ticket and the business-day read all separate a self-service sale from a counter one, and a
 * sale cannot have been made in two places.
 *
 * <p>The two rules the rest of the product reads off this enum are stated once here: a staff-entered order names
 * the member who entered it and a diner's order names nobody, and a takeout sale carries no service charge,
 * because that charge pays for table service nobody performed. Delivery and pickup-with-an-ETA are not channels of
 * this product yet; adding one later widens this enum and the database's check, and remodels nothing.
 */
public enum OrderChannel {

    /** A diner ordering from a table or chair QR code. */
    DINE_IN_QR,

    /** A staff member entering a dine-in order for a table of this restaurant. */
    DINE_IN_STAFF,

    /** Food carried out, sold at the restaurant's {@code Counter} service point. */
    TAKEOUT;

    /** True when a staff member created the order, which is exactly when the order names its author. */
    public boolean isStaffEntered() {
        return this != DINE_IN_QR;
    }

    /** True when the order is for a table of the dining room rather than for the counter. */
    public boolean namesATable() {
        return this != TAKEOUT;
    }

    /** True when the restaurant's service charge rate applies to the order (see {@code docs/service-charge-summary.md}). */
    public boolean carriesServiceCharge() {
        return this != TAKEOUT;
    }

    /** Parses a channel name from a staff request; an unknown name is not a channel. */
    public static Optional<OrderChannel> parse(String name) {
        for (OrderChannel channel : values()) {
            if (channel.name().equals(name)) {
                return Optional.of(channel);
            }
        }
        return Optional.empty();
    }
}
