package ph.quickdish.api.payment;

import java.math.BigDecimal;

/** Whole centavos as pesos, for the few problem details that name an amount. */
final class Money {

    private Money() {
    }

    /**
     * Exact: an integer count of centavos moved two places is never rounded, so this introduces no rounding point
     * and the figure a cashier reads is the figure the server holds.
     */
    static String pesos(long centavos) {
        return BigDecimal.valueOf(centavos).movePointLeft(2).toPlainString();
    }
}
