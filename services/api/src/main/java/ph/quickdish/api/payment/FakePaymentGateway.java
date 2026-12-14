package ph.quickdish.api.payment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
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

    /** Where a fake claim link points: a host that resolves nowhere, so nothing can follow it by accident. */
    static final String CLAIM_LINK_BASE = "https://transfer.example.test/";

    private final String checkoutBaseUrl;
    private final String refundOutcome;
    private final boolean refundClaimLink;
    private final FakeRefundLedger refunds;

    FakePaymentGateway(PaymentProperties properties, FakeRefundLedger refunds) {
        this.checkoutBaseUrl = properties.fake().checkoutBaseUrl();
        this.refundOutcome = properties.fake().refundOutcome();
        this.refundClaimLink = properties.fake().refundClaimLink();
        this.refunds = refunds;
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
     * A refund of a fake payment: the same refund always gets the same provider id, and what it answers is the
     * configured outcome. It uses no credentials, so a restaurant with no PayMongo keys can be exercised end to
     * end.
     *
     * <p>It deliberately does not enforce the provider's minimum amount, its one-refund-at-a-time rule or its
     * per-method windows. Those are this product's own refusals, and a test that wants to prove one must see it
     * come from {@link RefundService}, not from a fake pretending to be a provider.
     */
    @Override
    public ProviderRefund createRefund(CreateRefundCommand command) {
        String providerRefundId = "ref_fake_" + fingerprint(command.refundId().toString());
        if ("rejected".equals(refundOutcome)) {
            throw new PaymentGatewayException(PaymentGatewayException.Kind.REJECTED, "FAKE_REJECTED",
                    "The fake gateway is configured to refuse refunds");
        }
        RefundStatus status = "pending".equals(refundOutcome) ? RefundStatus.PENDING : RefundStatus.SUCCEEDED;
        String claimLink = refundClaimLink ? CLAIM_LINK_BASE + command.refundId() : null;
        ProviderRefund refund = new ProviderRefund(providerRefundId, status, command.amountCentavos(), claimLink);
        refunds.remember(command.providerPaymentId(), new FakeRefundLedger.Entry(providerRefundId,
                command.refundId(), status, command.amountCentavos(), claimLink, 0));
        return refund;
    }

    /** The refunds this process created for that payment, which is exactly the scope a fake should have. */
    @Override
    public RefundListing listRefunds(ListRefundsCommand command) {
        List<FakeRefundLedger.Entry> remembered = refunds.forPayment(command.providerPaymentId());
        List<RefundListing.Entry> page = new ArrayList<>();
        boolean after = command.after() == null || command.after().isBlank();
        for (FakeRefundLedger.Entry entry : remembered) {
            if (!after) {
                after = entry.providerRefundId().equals(command.after());
                continue;
            }
            if (page.size() == command.limit()) {
                return new RefundListing(page, true);
            }
            page.add(new RefundListing.Entry(new ProviderRefund(entry.providerRefundId(), entry.status(),
                    entry.amountCentavos(), entry.claimLink()), entry.refundId()));
        }
        return new RefundListing(page, false);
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
