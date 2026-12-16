package ph.quickdish.api.tenant;

/**
 * Which payment model a restaurant runs. It is restaurant-wide and never per table: two payment models live on one
 * floor at one moment is the one thing a restaurant's staff cannot be asked to hold in their heads.
 *
 * <p>{@link #PAY_PER_ORDER} is the default and is exactly how every restaurant behaved before tabs existed: each
 * order is paid for on its own and a verified webhook releases it to the kitchen. {@link #TABLE_TAB} makes a
 * diner's order a round on the table's running tab: it reaches the kitchen the moment it is placed and the money
 * hangs off the tab's shares.
 */
public enum OrderingMode {

    /** Every order is its own payment. The chair QR starts a checkout. */
    PAY_PER_ORDER,

    /** Orders are rounds on a table's tab, settled by shares. The chair QR joins the table's tab. */
    TABLE_TAB;

    /** True for the mode in which a table has a running bill. */
    public boolean usesTabs() {
        return this == TABLE_TAB;
    }

    /**
     * The mode as stored, with a null read as {@link #PAY_PER_ORDER}: that is how a row written before this
     * column existed behaved, so nothing is invented for it.
     */
    public static OrderingMode orDefault(String value) {
        return value == null || value.isBlank() ? PAY_PER_ORDER : valueOf(value);
    }
}
