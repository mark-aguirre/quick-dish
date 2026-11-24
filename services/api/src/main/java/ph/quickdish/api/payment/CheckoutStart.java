package ph.quickdish.api.payment;

import java.util.UUID;

/**
 * The result of starting a checkout: where to send the customer to pay, and the credentials to read the order later.
 * It is a server-to-server value for the customer BFF, which keeps {@code orderAccessToken} in an HttpOnly cookie and
 * gives the browser only the order's public id and the checkout URL. It carries no merchant credential, no internal id
 * and nothing of the provider's response beyond the checkout URL.
 *
 * @param orderPublicId the order's public id, as used in status URLs
 * @param orderAccessToken the 256-bit order access token (43 URL-safe Base64 characters). It is the same value on a
 *        repeat of the same checkout request, so a lost response loses nothing. Never log it
 * @param checkoutUrl the provider's hosted checkout page: HTTPS on the approved checkout host
 * @param amountCentavos what the customer will pay, in PHP centavos
 * @param currency always {@code PHP} in V1
 */
public record CheckoutStart(UUID orderPublicId, String orderAccessToken, String checkoutUrl, long amountCentavos,
        String currency) {

    /** Omits the token and the URL (its fragment is a key to the hosted page) so neither reaches a log. */
    @Override
    public String toString() {
        return "CheckoutStart[orderPublicId=%s, amountCentavos=%d, currency=%s]".formatted(orderPublicId,
                amountCentavos, currency);
    }
}
