package ph.quickdish.api.offline;

/**
 * The only acts a terminal may perform while it cannot reach the API, all of them cash. The column is restricted
 * to this list by CHECK, so a card or e-wallet payment is not merely refused by a screen: it cannot be queued at
 * all. Whether a provider payment succeeded is the provider's answer, and it cannot be reached without the
 * provider, so it is never promised.
 */
public enum OfflineCommandKind {

    COLLECT_ORDER_CASH,
    COLLECT_SHARE_CASH,
    RECORD_DRAWER_MOVEMENT,
    HOLD_CART
}
