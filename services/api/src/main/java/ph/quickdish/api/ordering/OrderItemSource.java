package ph.quickdish.api.ordering;

/** Where an order line came from. It is part of the line snapshot and never changes. */
enum OrderItemSource {
    /** The customer put the line in their cart. */
    CUSTOMER,
    /** A merchant promotion added the line as a reward. */
    PROMOTION_REWARD
}
