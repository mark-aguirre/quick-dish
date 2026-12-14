package ph.quickdish.api.ordering;

/**
 * Why a staff member cancelled or refunded an order. {@link #OTHER} always carries a note, which is then the only
 * explanation there is. The names are stored as text and constrained by the database, both on the action trail
 * ({@code order_staff_actions_reason_valid}) and on the refund table the money side owns.
 */
public enum OrderActionReason {
    CUSTOMER_CANCELLED("The diner asked to cancel."),
    ITEM_UNAVAILABLE("An item wasn't available."),
    WRONG_ORDER("The order was wrong."),
    KITCHEN_ERROR("The kitchen couldn't make this order."),
    DUPLICATE_ORDER("This was a duplicate order."),
    PRICE_DISPUTE("The price was corrected."),
    OTHER("The restaurant cancelled this order.");

    private final String dinerSentence;

    OrderActionReason(String dinerSentence) {
        this.dinerSentence = dinerSentence;
    }

    /**
     * The one fixed sentence the diner's status page shows for this reason. It is never the staff member's own
     * note, which is written for colleagues and which the diner never sees, and never the reason code itself.
     */
    public String dinerSentence() {
        return dinerSentence;
    }
}
