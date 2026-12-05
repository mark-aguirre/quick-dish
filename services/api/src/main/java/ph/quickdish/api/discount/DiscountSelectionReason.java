package ph.quickdish.api.discount;

/**
 * Why one option was selected over the other. There is deliberately no {@code CLAIM_CANCELLED}: no path writes a
 * calculation for a cancelled claim, so a cancelled claim has no selection at all.
 */
public enum DiscountSelectionReason {
    MERCHANT_LOWER_PAYABLE,
    STATUTORY_LOWER_PAYABLE,
    EQUAL_PAYABLE_STATUTORY_PREFERRED,
    NO_STATUTORY_BENEFIT,
    CLAIM_REJECTED,
    /** Release 2 only: the diner asked for the statutory benefit. */
    CUSTOMER_SELECTED_STATUTORY,
    /** Release 2 only: the diner asked to keep the merchant promotion, which costs them no more. */
    CUSTOMER_SELECTED_MERCHANT
}
