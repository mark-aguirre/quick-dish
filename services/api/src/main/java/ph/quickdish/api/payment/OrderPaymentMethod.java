package ph.quickdish.api.payment;

/**
 * How an order was paid, at the only grain a console needs: money taken at the counter, or money taken through a
 * payment provider. It is deliberately not the provider's own method name — the console asks it one question,
 * which act to ask a manager to approve, and giving cash back out of the drawer is a different act from reversing
 * a provider charge.
 */
public enum OrderPaymentMethod {

    /** Taken at the counter, in the drawer. Giving it back needs {@code PAYMENT_CASH_VOID}. */
    CASH,

    /** Taken through a payment provider. Giving it back needs {@code ORDER_REFUND}. */
    PROVIDER
}
