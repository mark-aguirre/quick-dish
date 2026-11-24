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
 * <p>Like the real gateway it is idempotent per order: the same order always gets the same session, and the checkout
 * URL passes the same approved-host validation. It uses no credentials, so a restaurant without PayMongo keys can
 * still be exercised; nothing it returns can be paid.
 */
@Component
@Profile("(test | local-e2e) & !prod & !production")
@ConditionalOnProperty(name = "quickdish.payment.gateway", havingValue = "fake")
final class FakePaymentGateway implements PaymentGateway {

    static final String PROVIDER = "FAKE";

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public HostedCheckoutSession createHostedCheckout(CreateHostedCheckoutCommand command) {
        String id = "cs_fake_" + fingerprint(command.orderId().toString());
        return new HostedCheckoutSession(id, "https://" + HostedCheckoutSession.APPROVED_HOST + "/" + id + "#fake",
                null);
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
