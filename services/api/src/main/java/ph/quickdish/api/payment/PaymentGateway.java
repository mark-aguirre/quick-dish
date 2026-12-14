package ph.quickdish.api.payment;

/**
 * Creates hosted checkout sessions at a payment provider. The provider is a port: production uses
 * {@link PayMongoGateway}, tests and local end-to-end runs may use {@link FakePaymentGateway}.
 *
 * <p>Implementations are called without a database transaction (the call is network I/O), must be safe to repeat for
 * the same order (the second call must yield the same session), and never log credentials or provider payloads.
 */
public interface PaymentGateway {

    /** The provider name stored with the payment, for example {@code PAYMONGO}. */
    String provider();

    /**
     * Creates, or recovers after a retry, the hosted checkout session of one order.
     *
     * @return a validated session; its checkout URL is always HTTPS on the provider's approved checkout host
     * @throws PaymentGatewayException {@link PaymentGatewayException.Kind#RETRYABLE} when the provider may succeed
     *         later (timeout, network error, 5xx, rate limit), {@link PaymentGatewayException.Kind#REJECTED} when
     *         repeating the same request cannot succeed (no credentials, provider 4xx, unsafe response)
     */
    HostedCheckoutSession createHostedCheckout(CreateHostedCheckoutCommand command);

    /**
     * Closes an unpaid hosted checkout session at the provider, so it can never be paid afterwards. Safe to repeat
     * for one session.
     *
     * @return what the provider says became of the session; only {@link HostedCheckoutExpiry#EXPIRED} means nobody
     *         can pay it any more
     * @throws PaymentGatewayException {@link PaymentGatewayException.Kind#RETRYABLE} when the provider may answer
     *         later, {@link PaymentGatewayException.Kind#REJECTED} when repeating cannot succeed. The caller must
     *         treat both as "unknown" and keep whatever the session is still holding.
     */
    HostedCheckoutExpiry expireHostedCheckout(ExpireHostedCheckoutCommand command);

    /**
     * Creates a refund of one captured payment. Called without a transaction; safe to repeat for one refund id,
     * which is what the command's idempotency key is for.
     *
     * <p>The port stops at these two methods: which methods may be refunded, and whether a partial refund is
     * allowed, is {@link RefundPolicy}'s alone, so there is exactly one place that decides it and one way to test
     * it.
     *
     * @return the provider's decision; never a request, because an answer this product cannot read is a failure
     * @throws PaymentGatewayException {@link PaymentGatewayException.Kind#RETRYABLE} when the provider may answer
     *         later (timeout, network error, 5xx, rate limit) or answered something unsafe, so the refund stays
     *         requested for the safety net; {@link PaymentGatewayException.Kind#REJECTED} when repeating the same
     *         request cannot succeed, so the refund is failed with a stable code
     */
    ProviderRefund createRefund(CreateRefundCommand command);

    /**
     * Every refund the provider holds for one payment. A read: it moves no money and is safe to repeat, which is
     * why the safety net asks before it ever sends a request again.
     *
     * @throws PaymentGatewayException with the same two kinds as {@link #createRefund}; a listing that cannot be
     *         read leaves every refund of that payment exactly as it was
     */
    RefundListing listRefunds(ListRefundsCommand command);
}
