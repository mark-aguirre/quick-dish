package ph.quickdish.api.reports;

/**
 * Which cut of a window a breakdown groups by, and which of the two shapes its SQL takes.
 *
 * <p>{@link #ITEM} and {@link #CATEGORY} are counted from the order lines, so their money is the line's own: the
 * menu value less the promotion discount that line carried. A statutory benefit and a refund are properties of a
 * whole order and cannot be attributed to a line without re-running the calculator, so they are not in those rows.
 * Every other dimension is counted from the orders themselves, so its money is the charged total less the refunds
 * that settled against it — real net sales.
 *
 * <p>{@link #TABLE} and {@link #CHAIR} group on the labels frozen on the order at checkout, which is why a later
 * rename does not restate history. {@link #CATEGORY} has no frozen form to group on, so it follows the product's
 * current category: re-categorising a menu does restate history by category, never by item and never by total.
 */
enum SalesDimension {

    ITEM(true),
    CATEGORY(true),
    HOUR(false),
    TABLE(false),
    CHAIR(false),
    PAYMENT_METHOD(false);

    private final boolean lineLevel;

    SalesDimension(boolean lineLevel) {
        this.lineLevel = lineLevel;
    }

    /** Whether the rows are counted from order lines rather than from whole orders. */
    boolean lineLevel() {
        return lineLevel;
    }

    /** Whether the rows carry a unit count. Only an item has units; a category mixes them. */
    boolean countsUnits() {
        return this == ITEM;
    }

    /**
     * The grouping expression, as a literal chosen from this closed enum and never from request text, so no value
     * a caller controls reaches the statement.
     */
    String groupExpression() {
        return switch (this) {
            case ITEM -> "i.product_name";
            case CATEGORY -> "coalesce(c.name, 'Uncategorised')";
            case HOUR -> "to_char(pd.business_hour, 'FM00') || ':00-' || to_char(pd.business_hour, 'FM00') || ':59'";
            case TABLE -> "pd.table_label";
            case CHAIR -> "pd.table_label || coalesce(' / ' || pd.chair_label, ' / Whole table')";
            case PAYMENT_METHOD -> "coalesce(pd.payment_method, 'Unrecorded')";
        };
    }

    /**
     * How the rows are ordered. Every dimension answers "what earns most" and is ordered by net sales, except the
     * hour of day, which answers "when is the rush" and is only readable in clock order.
     */
    String orderExpression() {
        return this == HOUR ? "label asc" : "net_centavos desc, label asc";
    }

    /** The column heading the export uses for the grouped value. */
    String label() {
        return switch (this) {
            case ITEM -> "Item";
            case CATEGORY -> "Category";
            case HOUR -> "Hour";
            case TABLE -> "Table";
            case CHAIR -> "Chair";
            case PAYMENT_METHOD -> "Payment method";
        };
    }

    /** The filename part of this dimension's export. */
    String slug() {
        return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
    }
}
