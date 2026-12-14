package ph.quickdish.api.payment;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import java.time.Duration;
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
 * Every refund error code PayMongo documents, in both of the vocabularies it publishes, mapped to the
 * classification and {@code failure_code} of §7.8's table. Anything unrecognised stays retryable, which is the safe
 * direction: the safety net reads the payment's refunds before a refund is ever recorded as failed.
 */
@ExtendWith(OutputCaptureExtension.class)
class RefundFailureClassificationTest {

    private static final String REFUND_PATH = "/v1/refunds";
    private static final String SECRET = "sk_test_AAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String PROVIDER_MARKER = "provider-detail-marker-7b2e";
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
                new PaymentGatewayCredential(CASA.value(), PaymentEnvironment.TEST, SECRET, List.of("card"))));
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

    // ------------------------------------------------------------- the reference's fourteen documented codes

    @ParameterizedTest
    @CsvSource({
            "provider_processing_error,RETRYABLE,PROVIDER_PROCESSING_ERROR",
            "resource_processing_error,RETRYABLE,RESOURCE_PROCESSING_ERROR",
            "resource_processing_state,REJECTED,PROVIDER_REFUND_IN_FLIGHT",
            "resource_pending_state,REJECTED,PROVIDER_REFUND_IN_FLIGHT",
            "available_balance_insufficient,REJECTED,BALANCE_INSUFFICIENT",
            "allowed_date_exceeded,REJECTED,WINDOW_CLOSED",
            "parameter_above_maximum,REJECTED,AMOUNT_NOT_ALLOWED",
            "payment_method_not_allowed,REJECTED,METHOD_NEEDS_PAYMONGO",
            "resource_disputed_state,REJECTED,PAYMENT_DISPUTED",
            "resource_failed_state,REJECTED,PAYMENT_NOT_PAID",
            "resource_not_found,REJECTED,PAYMENT_UNKNOWN",
            "livemode_mismatched,REJECTED,ENVIRONMENT_MISMATCH",
            "parameter_invalid,REJECTED,METHOD_NOT_REFUNDABLE",
            "refund_not_allowed,REJECTED,METHOD_NOT_REFUNDABLE"})
    void eachDocumentedErrorCodeCarriesItsOwnClassificationAndFailureCode(String providerCode, Kind kind,
            String failureCode) {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refusal(400, providerCode)));

        assertThatThrownBy(() -> gateway.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(kind);
                    assertThat(failure.failureCode()).isEqualTo(failureCode);
                });
    }

    // ------------------------------------------------------- the refunds guide's three alternative names [R7]

    @ParameterizedTest
    @CsvSource({
            "payment_not_found,REJECTED,PAYMENT_UNKNOWN",
            "refund_amount_exceeds_payment,REJECTED,AMOUNT_NOT_ALLOWED",
            "payment_not_refundable,REJECTED,PAYMENT_NOT_PAID"})
    void theRefundsGuidesOwnNamesForThreeOfTheSameFailuresAreAcceptedToo(String providerCode, Kind kind,
            String failureCode) {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refusal(400, providerCode)));

        assertThatThrownBy(() -> gateway.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(kind);
                    assertThat(failure.failureCode()).isEqualTo(failureCode);
                });
    }

    @Test
    void anOverRefundIsRejectedRatherThanResentUntilItsAttemptsRunOut() {
        // Without the guide's second vocabulary this would be UNSAFE_RESPONSE and therefore retryable, and the
        // staff screen would say "we're confirming this refund" for as long as the attempts lasted.
        provider.stubFor(post(urlEqualTo(REFUND_PATH))
                .willReturn(refusal(400, "refund_amount_exceeds_payment")));

        assertThatThrownBy(() -> gateway.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class,
                        failure -> assertThat(failure.kind()).isEqualTo(Kind.REJECTED));
    }

    // ------------------------------------------------------------------------- everything else is retryable

    @ParameterizedTest
    @ValueSource(strings = {"some_new_code", "unknown", "refund_mysteriously_declined", ""})
    void anUnrecognisedCodeStaysRetryableSoNothingIsRecordedAsFailed(String providerCode) {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refusal(400, providerCode)));

        assertThatThrownBy(() -> gateway.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(Kind.RETRYABLE);
                    assertThat(failure.failureCode()).isEqualTo("UNSAFE_RESPONSE");
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 409, 425, 429, 500, 502, 503, 504})
    void aBusyOrBrokenProviderIsRetryableByStatusWhenItNamesNoCodeWeKnow(int status) {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refusal(status, "some_new_code")));

        assertThatThrownBy(() -> gateway.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(Kind.RETRYABLE);
                    assertThat(failure.failureCode()).isEqualTo("HTTP_" + status);
                });
    }

    @Test
    void aDocumentedCodeDecidesEvenOnAStatusThatWouldOtherwiseBeRetryable() {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refusal(409, "resource_pending_state")));

        assertThatThrownBy(() -> gateway.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(Kind.REJECTED);
                    assertThat(failure.failureCode()).isEqualTo("PROVIDER_REFUND_IN_FLIGHT");
                });
    }

    @Test
    void theFirstCodeTheAnswerListsThatWeRecogniseDecides() {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(aResponse().withStatus(400)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"errors\":[{\"code\":\"some_new_code\"},{\"code\":\"allowed_date_exceeded\"}]}")));

        assertThatThrownBy(() -> gateway.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class,
                        failure -> assertThat(failure.failureCode()).isEqualTo("WINDOW_CLOSED"));
    }

    @Test
    void aCodeInAnotherCaseIsStillTheSameCode() {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refusal(400, "ALLOWED_DATE_EXCEEDED")));

        assertThatThrownBy(() -> gateway.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class,
                        failure -> assertThat(failure.failureCode()).isEqualTo("WINDOW_CLOSED"));
    }

    @Test
    void aTimeoutAndADroppedConnectionAreRetryableWithTheirOwnCodes() {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(aResponse().withStatus(200).withFixedDelay(3_500)
                .withBody("{}")));
        assertThatThrownBy(() -> gateway.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(Kind.RETRYABLE);
                    assertThat(failure.failureCode()).isEqualTo("TIMEOUT");
                });

        provider.resetAll();
        provider.stubFor(post(urlEqualTo(REFUND_PATH))
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        assertThatThrownBy(() -> gateway.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class,
                        failure -> assertThat(failure.kind()).isEqualTo(Kind.RETRYABLE));
    }

    @Test
    void aRestaurantWithNoCredentialsIsRejectedWithoutTheProviderBeingCalled() {
        PaymentCredentialService none = mock(PaymentCredentialService.class);
        when(none.findForCheckout(CASA.value(), PaymentEnvironment.TEST)).thenReturn(Optional.empty());
        String origin = "http://localhost:" + provider.port();
        PayMongoGateway unconfigured = new PayMongoGateway(none, new PaymentProperties(PaymentEnvironment.TEST,
                new PayMongo(origin, Duration.ofSeconds(2), Duration.ofMillis(1500), origin + REFUND_PATH,
                        origin + "/qrph" + REFUND_PATH),
                Reservation.defaults(), PaymentProperties.Fake.none()));

        assertThatThrownBy(() -> unconfigured.createRefund(command()))
                .isInstanceOfSatisfying(PaymentGatewayException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(Kind.REJECTED);
                    assertThat(failure.failureCode()).isEqualTo("NO_CREDENTIALS");
                });
        provider.verify(0, com.github.tomakehurst.wiremock.client.WireMock
                .postRequestedFor(urlEqualTo(REFUND_PATH)));
    }

    // -------------------------------------------------------------------------------------- what is logged

    @Test
    void theTwoFaultsAnOperatorMustSeeAreLoudAndNothingSensitiveIsInThem(CapturedOutput output) {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refusal(404, "resource_not_found")));
        assertThatThrownBy(() -> gateway.createRefund(command())).isInstanceOf(PaymentGatewayException.class);
        provider.resetAll();
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refusal(400, "livemode_mismatched")));
        assertThatThrownBy(() -> gateway.createRefund(command())).isInstanceOf(PaymentGatewayException.class);

        assertThat(output.getAll()).contains("PAYMENT_UNKNOWN").contains("ENVIRONMENT_MISMATCH");
        assertThat(output.getAll()).doesNotContain(SECRET).doesNotContain(PROVIDER_MARKER)
                .doesNotContain("pay_AbCdEf1234567890");
    }

    @Test
    void noRefundFailureMessageEchoesTheProvidersBodyOrOurCredentials() {
        provider.stubFor(post(urlEqualTo(REFUND_PATH)).willReturn(refusal(400, "available_balance_insufficient")));

        PaymentGatewayException failure = (PaymentGatewayException) assertThatThrownBy(
                () -> gateway.createRefund(command())).actual();

        assertThat(failure.getMessage()).doesNotContain(PROVIDER_MARKER).doesNotContain(SECRET)
                .doesNotContain("pay_AbCdEf1234567890");
        assertThat(failure.toString()).doesNotContain(PROVIDER_MARKER).doesNotContain(SECRET);
        assertThat(failure.getCause()).isNull();
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder refusal(int status,
            String providerCode) {
        return aResponse().withStatus(status).withHeader("Content-Type", "application/json")
                .withBody("{\"errors\":[{\"code\":\"%s\",\"detail\":\"%s\"}]}".formatted(providerCode,
                        PROVIDER_MARKER));
    }

    private static CreateRefundCommand command() {
        return new CreateRefundCommand(CASA, PaymentEnvironment.TEST, REFUND_ID, "pay_AbCdEf1234567890", "card",
                14_286, "others", "20260323-0007");
    }
}
