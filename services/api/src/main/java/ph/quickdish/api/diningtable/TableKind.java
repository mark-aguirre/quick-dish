package ph.quickdish.api.diningtable;

/**
 * What a {@code dining_tables} row is. {@link #TABLE} is a table of the dining room, with chairs and QR codes.
 * {@link #COUNTER} is the one reserved service point a takeout sale is attached to: it has no chairs, no scene
 * token and no QR code anywhere, and it is excluded from the staff table list and from the scene resolver.
 *
 * <p>It exists because {@code orders.table_id} and {@code orders.table_label} are not null and are read in more
 * than a hundred places — the kitchen board, the printed ticket, the receipt, the payments screen, the claim
 * detail, the promotion analytics and the by-table report. A service point touches none of them, and "Counter" is
 * a truthful answer to "where was this sold".
 */
enum TableKind {
    TABLE,
    COUNTER
}
