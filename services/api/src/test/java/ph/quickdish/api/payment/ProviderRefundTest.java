package ph.quickdish.api.payment;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.payment.PaymentGatewayException.Kind;
import ph.quickdish.api.payment.PaymentProperties.PayMongo;
import ph.quickdish.api.payment.PaymentProperties.Reservation;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;
import ph.quickdish.api.tenant.PaymentGatewayCredential;

/**
 * What this product will and will not believe about one refund: the provider refund id's shape, the four
 * documented statuses as our three, amount equality with the request, the one rail's claim link, and the answers
 * that are refused as unsafe so the refund stays requested for the safety net instead of being written as a
 * success.
 */
@ExtendWith(OutputCaptureExtension.class)
class ProviderRefundTest {

    private static final String REFUND_PATH = "/v1/refunds";
    private static final String SECRET = "sk_test_AAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String CLAIM_LINK = "https://transfer.paymongo.test/claim/abc123";
    private static final TenantId CASA = new TenantId(UUID.fromString("11111111-1111-4111-8111-111111111111"));
    private static final UUID REFUND_ID = UUID.fromString("dddddddd-dddd-4ddd-8ddd-dddddddddddd");

    private WireMockServer provider;
    private PayMongoGateway gateway;

    @BeforeEach
    void start() {
        provider = new WireMockServer(options().dynamicPort());
        provider.start();
        PaymentCredentialService credentials = mock(PaymentCredentialService.class);
        when(credentials.findForCheckout(CASA.value(), PaymentEnvironment.TEST)).thenReturn(Optional.of(
                new PaymentGatewayCredential(CASA.value(), PaymentEnvironment.TEST, SECRET,
                        List.of("card", "gcash", "paymaya", "qrph"))));
        String origin = "http://localhost:" + provider.port();
        gateway = new PayMongoGateway(credentials, new PaymentProperties(PaymentEnvironment.TEST,
                new PayMongo(origin, Duration.ofSeconds(2), Duration.ofMillis(1500), origin + REFUND_PATH,
                        origin + "/qrph" + REFUND_PATH),
                Reservation.defaults(), PaymentProperties.Fake.none()));
    }

    @AfterEach
    void stop() {
        provider.stop();
    }

    // -------------------------------------------------------------------------------------- the id's format

    @ParameterizedTest
    @ValueSource(strings = {"ref_AbCdEf1234567890", "rf_AbCdEf1234567890", "ref_fake_0123456789ab"})
    void aProviderRefundIdInTheDocumentedShapeIsAccepted(String id) {
        assertThat(new ProviderRefund(id, RefundStatus.SUCCEEDED, 14_286, null).providerRefundId())
                .isEqualTo(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ref_", "ref_short", "refund_AbCdEf1234567890", "pay_AbCdEf1234567890",
            "ref_has space", "ref_has-dash1234", "REF_AbCdEf1234567890"})
    void aProviderRefundIdOutsideTheDocumentedShapeIsRefused(String id) {
        assertThatThrownBy(() -> new ProviderRefund(id, RefundStatus.SUCCEEDED, 14_286, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProviderRefund(null, RefundStatus.SUCCEEDED, 14_286, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aProviderRefundIdAtAndBeyondTheDocumentedLengthIsAcceptedThenRefused() {
        assertThat(new ProviderRefund("ref_" + "a".repeat(100), RefundStatus.SUCCEEDED, 1, null)
                .providerRefundId()).hasSize(104);
        assertThatThrownBy(() -> new ProviderRefund("ref_" + "a".repeat(101), RefundStatus.SUCCEEDED, 1, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ----------------------------------------------------------------------------------- the four statuses

    @ParameterizedTest
    @CsvSource({"succeeded,SUCCEEDED", "pending,PENDING", "processing,PENDING", "failed,FAILED",
            "SUCCEEDED,SUCCEEDED", "Processing,PENDING"})
    void theProvidersFourDocumentedStatusesBecomeOurThree(String providerStatus, RefundStatus expected) {
        assertThat(ProviderRefund.statusOf(providerStatus)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancelled", "requested", "refunded", "unknown", "", "succeeded "})
    void aStatusOutsideTheDocumentedFourIsNoAnswerAtAll(String providerStatus) {
        assertThat(ProviderRefund.statusOf(providerStatus)).isNull();
        assertThat(ProviderRefund.statusOf(null)).isNull();
    }

    @Test
    void ourOwnWaitingStateIsNeverAProviderAnswer() {
        assertThatThrownBy(() -> new ProviderRefund("ref_AbCdEf1234567890", RefundStatus.REQUESTED, 100, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("a decision");
    }

    @ParameterizedTest
    @ValueSource(strings = {"succeeded", "pending", "processing", "failed"})
    void eachDocumentedStatusIsReadBackFromARealAnswerBody(String providerStatus) {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refundAnswer(providerStatus, 14_286, null)));

        ProviderRefund refund = gateway.createRefund(command(14_286, "card"));

        assertThat(refund.status()).isEqualTo(ProviderRefund.statusOf(providerStatus));
        assertThat(refund.providerRefundId()).isEqualTo("ref_AbCdEf1234567890");
        assertThat(refund.amountCentavos()).isEqualTo(14_286);
    }

    @Test
    void aStatusValueOutsideTheDocumentedFourIsAnUnsafeAnswer() {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refundAnswer("cancelled", 14_286, null)));

        assertThatThrownBy(() -> gateway.createRefund(command(14_286, "card")))
                .isInstanceOfSatisfying(PaymentGatewayException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(Kind.RETRYABLE);
                    assertThat(failure.failureCode()).isEqualTo("UNSAFE_RESPONSE");
                });
    }

    // ---------------------------------------------------------------------------------------- the amount

    @Test
    void anAmountThatIsNotTheOneAskedForIsAnUnsafeAnswer() {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refundAnswer("succeeded", 14_285, null)));

        assertThatThrownBy(() -> gateway.createRefund(command(14_286, "card")))
                .isInstanceOfSatisfying(PaymentGatewayException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(Kind.RETRYABLE);
                    assertThat(failure.failureCode()).isEqualTo("UNSAFE_RESPONSE");
                });
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void aNonPositiveAmountIsNotARefund(long amountCentavos) {
        assertThatThrownBy(() -> new ProviderRefund("ref_AbCdEf1234567890", RefundStatus.SUCCEEDED, amountCentavos,
                null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCurrencyThatIsNotPesosIsAnUnsafeAnswer() {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("""
                        {"data":{"id":"ref_AbCdEf1234567890","type":"refund","attributes":{
                          "amount":14286,"currency":"USD","status":"succeeded"}}}
                        """)));

        assertThatThrownBy(() -> gateway.createRefund(command(14_286, "card")))
                .isInstanceOfSatisfying(PaymentGatewayException.class,
                        failure -> assertThat(failure.failureCode()).isEqualTo("UNSAFE_RESPONSE"));
    }

    // -------------------------------------------------------------------------------------- the claim link

    @Test
    void aClaimLinkIsKeptOnlyWhenItIsAnAbsoluteHttpsUrl() {
        assertThat(new ProviderRefund("ref_AbCdEf1234567890", RefundStatus.PENDING, 100, CLAIM_LINK).claimLink())
                .isEqualTo(CLAIM_LINK);
        assertThat(new ProviderRefund("ref_AbCdEf1234567890", RefundStatus.PENDING, 100, null).claimLink())
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://transfer.paymongo.test/claim/abc", "//transfer.paymongo.test/claim/abc",
            "/claim/abc", "javascript:alert(1)", "https://transfer.paymongo.test/claim/ abc",
            "https://transfer.paymongo.test/claim/a\nb", "transfer.paymongo.test/claim/abc", ""})
    void aClaimLinkThatIsNotASafeAbsoluteHttpsUrlIsRefused(String link) {
        assertThatThrownBy(() -> new ProviderRefund("ref_AbCdEf1234567890", RefundStatus.PENDING, 100, link))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aClaimLinkLongerThanTheStoredColumnIsRefused() {
        String tooLong = "https://transfer.paymongo.test/claim/" + "a".repeat(513);

        assertThatThrownBy(() -> new ProviderRefund("ref_AbCdEf1234567890", RefundStatus.PENDING, 100, tooLong))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aClaimLinkNeverReachesALogOrAStringForm(CapturedOutput output) {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refundAnswer("pending", 14_286, CLAIM_LINK)));

        ProviderRefund refund = gateway.createRefund(command(14_286, "card"));

        assertThat(refund.claimLink()).isEqualTo(CLAIM_LINK);
        assertThat(refund.toString()).doesNotContain(CLAIM_LINK).contains("PENDING").contains("14286");
        assertThat(output.getAll()).doesNotContain(CLAIM_LINK);
    }

    // ----------------------------------------------------------------------- hostile and truncated bodies

    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "[]", "{}", "{\"data\":{}}",
            "{\"data\":{\"id\":\"ref_AbCdEf1234567890\"}}",
            "{\"data\":{\"id\":123,\"attributes\":{\"amount\":14286,\"currency\":\"PHP\",\"status\":\"succeeded\"}}}",
            "{\"data\":{\"id\":\"ref_AbCdEf1234567890\",\"attributes\":{\"amount\":\"14286\",\"currency\":\"PHP\",\"status\":\"succeeded\"}}}",
            "{\"data\":{\"id\":\"ref_AbCdEf1234567890\",\"attributes\":{\"amount\":14286.5,\"currency\":\"PHP\",\"status\":\"succeeded\"}}}",
            "{\"data\":{\"id\":\"ref_AbCdEf1234567890\",\"attributes\":{\"amount\":14286,\"currency\":\"PHP\"}}}",
            "{\"data\":{\"id\":\"ref_AbCdEf1234567890\",\"attributes\":{\"amount\":14286,\"currency\":\"PHP\",\"status\":\"succeeded\",\"transfer_link\":\"http://evil.example\"}}}"})
    void anAnswerThatCannotBeMadeSenseOfIsRetryableSoTheRefundStaysRequested(String body) {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody(body)));

        assertThatThrownBy(() -> gateway.createRefund(command(14_286, "card")))
                .isInstanceOfSatisfying(PaymentGatewayException.class,
                        failure -> assertThat(failure.kind()).isEqualTo(Kind.RETRYABLE));
    }

    // ------------------------------------------------------------------------------ the request it sends

    @Test
    void theDocumentedRequestCarriesTheAmountThePaymentOurReasonTheOrderNumberAndOurOwnRefundId() {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refundAnswer("succeeded", 14_286, null)));

        gateway.createRefund(command(14_286, "card"));

        LoggedRequest request = provider.findAll(postRequestedFor(urlEqualTo(REFUND_PATH))).get(0);
        assertThat(request.getHeader("Authorization")).isEqualTo("Basic " + Base64.getEncoder()
                .encodeToString((SECRET + ":").getBytes(StandardCharsets.UTF_8)));
        assertThat(request.getHeader("Idempotency-Key")).isEqualTo("quickdish:refund:" + REFUND_ID);
        assertThat(request.getBodyAsString())
                .contains("\"amount\":14286")
                .contains("\"payment_id\":\"pay_AbCdEf1234567890\"")
                .contains("\"reason\":\"requested_by_customer\"")
                .contains("QuickDish order #20260323-0007")
                .contains("\"quickdish_refund_id\":\"" + REFUND_ID + "\"")
                .doesNotContain("PYM_");
    }

    @Test
    void theOneRailTheProviderDocumentsOnItsOwnHostUsesThatCollection() {
        provider.stubFor(post(urlEqualTo("/qrph" + REFUND_PATH)).willReturn(refundAnswer("pending", 500,
                CLAIM_LINK)));
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refundAnswer("succeeded", 500, null)));

        assertThat(gateway.createRefund(command(500, "qrph")).claimLink()).isEqualTo(CLAIM_LINK);
        assertThat(gateway.createRefund(command(500, "QRPH")).claimLink()).isEqualTo(CLAIM_LINK);
        assertThat(gateway.createRefund(command(500, "card")).claimLink()).isNull();
        provider.verify(2, postRequestedFor(urlEqualTo("/qrph" + REFUND_PATH)));
        provider.verify(1, postRequestedFor(urlEqualTo(REFUND_PATH)));
    }

    // ------------------------------------------------------------------------------------- the listing

    @Test
    void aListingNamesThePaymentAndCarriesBackOurOwnRefundIdPerEntry() {
        provider.stubFor(get(urlPathEqualTo(REFUND_PATH)).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("""
                        {"has_more":true,"data":[
                          {"id":"ref_AbCdEf1234567890","attributes":{"amount":14286,"currency":"PHP",
                            "status":"succeeded","metadata":{"quickdish_refund_id":"%s"}}},
                          {"id":"ref_ZzZzZz9876543210","attributes":{"amount":14286,"currency":"PHP",
                            "status":"succeeded","metadata":{"quickdish_refund_id":"not-a-uuid"}}}]}
                        """.formatted(REFUND_ID))));

        RefundListing listing = gateway.listRefunds(new ListRefundsCommand(CASA, PaymentEnvironment.TEST,
                "pay_AbCdEf1234567890", 25, null));

        assertThat(listing.hasMore()).isTrue();
        assertThat(listing.entries()).hasSize(2);
        assertThat(listing.entries().get(0).quickdishRefundId()).isEqualTo(REFUND_ID);
        assertThat(listing.entries().get(1).quickdishRefundId()).isNull();
        LoggedRequest request = provider.findAll(getRequestedFor(urlPathEqualTo(REFUND_PATH))).get(0);
        assertThat(request.getUrl()).contains("data.attributes.payment_id=pay_AbCdEf1234567890")
                .contains("data.attributes.limit=25");
        assertThat(request.getHeader("Idempotency-Key")).isNull();
        assertThat(listing.toString()).doesNotContain("ref_AbCdEf1234567890");
    }

    @Test
    void aReadThatWasRefusedDecidesNothingAndStaysRetryable() {
        provider.stubFor(get(urlPathEqualTo(REFUND_PATH)).willReturn(aResponse().withStatus(404)));

        assertThatThrownBy(() -> gateway.listRefunds(new ListRefundsCommand(CASA, PaymentEnvironment.TEST,
                "pay_AbCdEf1234567890", 25, null)))
                .isInstanceOfSatisfying(PaymentGatewayException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(Kind.RETRYABLE);
                    assertThat(failure.failureCode()).isEqualTo("UNSAFE_RESPONSE");
                });
    }

    @Test
    void oneUnreadableEntryFailsTheWholeListingSoNoRefundIsMissed() {
        provider.stubFor(get(urlPathEqualTo(REFUND_PATH)).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("""
                        {"has_more":false,"data":[
                          {"id":"ref_AbCdEf1234567890","attributes":{"amount":14286,"currency":"PHP",
                            "status":"succeeded"}},
                          {"id":"ref_ZzZzZz9876543210","attributes":{"amount":14286,"currency":"PHP"}}]}
                        """)));

        assertThatThrownBy(() -> gateway.listRefunds(new ListRefundsCommand(CASA, PaymentEnvironment.TEST,
                "pay_AbCdEf1234567890", 25, null)))
                .isInstanceOf(PaymentGatewayException.class);
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder refundAnswer(String status,
            long amountCentavos, String claimLink) {
        String link = claimLink == null ? "null" : "\"" + claimLink + "\"";
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("""
                        {"data":{"id":"ref_AbCdEf1234567890","type":"refund","attributes":{
                          "amount":%d,"currency":"PHP","status":"%s","transfer_link":%s,
                          "metadata":{"quickdish_refund_id":"%s"}}}}
                        """.formatted(amountCentavos, status, link, REFUND_ID));
    }

    private static CreateRefundCommand command(long amountCentavos, String paymentMethod) {
        return new CreateRefundCommand(CASA, PaymentEnvironment.TEST, REFUND_ID, "pay_AbCdEf1234567890",
                paymentMethod, amountCentavos, "requested_by_customer", "20260323-0007");
    }
}
