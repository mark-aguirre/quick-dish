package ph.quickdish.api.catalog;

/** Tax classification copied from a product into every immutable order-item snapshot. */
public enum TaxTreatment {
    VATABLE,
    VAT_EXEMPT,
    ZERO_RATED
}
