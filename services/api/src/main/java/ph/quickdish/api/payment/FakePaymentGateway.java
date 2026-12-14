package ph.quickdish.api.payment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * A stand-in for PayMongo that never leaves the process, for automated tests and local end-to-end runs. It exists only
 * when all of these hold: the {@code test} or {@code local-e2e} profile is active, no {@code prod} or
 * {@code production} profile is active, and {@code quickdish.payment.gateway=fake} is set. In any other run (production
 * included) the bean is not created, so there is no switch that can turn a fake on there.
 *
 * <p>Like the real gateway it is idempotent per order: the same order always gets the same session. The checkout URL
 * is {@code ${quickdish.payment.fake.checkout-base-url}/{sessionId}}, so a local page can play the hosted checkout;
 * the base is required (the bean refuses to start without it) and must be https, or http on a loopback host only.
 * It uses no credentials, so a restaurant without PayMongo keys can still be exercised; nothing it returns can be
 * paid. PayMongo's own checkout host stays fixed and is never affected by this setting.
 */
@Component
@Profile("(test | local-e2e) & !prod & !production")
@ConditionalOnProperty(name = "quickdish.payment.gateway", havingValue = "fake")
final class FakePaymentGateway implements PaymentGateway {

    static final String PROVIDER = "FAKE";

    private final String checkoutBaseUrl;

    FakePaymentGateway(PaymentProperties properties) {
        this.checkoutBaseUrl = properties.fake().checkoutBaseUrl();
        if (checkoutBaseUrl == null) {
            throw new IllegalStateException("quickdish.payment.fake.checkout-base-url is required when "
                    + "quickdish.payment.gateway=fake");
        }
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public HostedCheckoutSession createHostedCheckout(CreateHostedCheckoutCommand command) {
        String id = "cs_fake_" + fingerprint(command.orderId().toString());
        return new HostedCheckoutSession(id, checkoutBaseUrl + "/" + id, null, PROVIDER);
    }

    /** Nothing it hands out can be paid, so a session it is asked to close is always closed. */
    @Override
    public HostedCheckoutExpiry expireHostedCheckout(ExpireHostedCheckoutCommand command) {
        return HostedCheckoutExpiry.EXPIRED;
    }

    /**
     * Not implemented yet: the fake's in-process refund memory and its configured outcome arrive with the gateway
     * work. Until then a refund asked of it is reported as retryable, which leaves the refund row requested for
     * the safety net rather than recording a success that never happened.
     */
    @Override
    public ProviderRefund createRefund(CreateRefundCommand command) {
        throw new PaymentGatewayException(PaymentGatewayException.Kind.RETRYABLE, "REFUND_NOT_IMPLEMENTED",
                "The fake gateway cannot refund yet");
    }

    /** Not implemented yet, for the same reason as {@link #createRefund}. */
    @Override
    public RefundListing listRefunds(ListRefundsCommand command) {
        throw new PaymentGatewayException(PaymentGatewayException.Kind.RETRYABLE, "REFUND_NOT_IMPLEMENTED",
                "The fake gateway cannot list refunds yet");
    }

    private static String fingerprint(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
