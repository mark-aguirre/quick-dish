package ph.quickdish.api.discount;

/**
 * What the claimant asked the selection to do. Created in release 1, because {@link SelectionInput} carries it,
 * {@link RecordedDiscountSelection} publishes it and the selector's rules 3 to 5 are written against it from the
 * start. Release 1 always passes {@code BEST} and never reaches those rules; release 2 adds the persisted column,
 * the request field and the two {@code CUSTOMER_SELECTED_*} outcomes.
 */
public enum DiscountPreference {
    BEST,
    STATUTORY,
    MERCHANT
}
