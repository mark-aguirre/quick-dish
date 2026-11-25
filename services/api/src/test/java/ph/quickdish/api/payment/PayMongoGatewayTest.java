package ph.quickdish.api.payment;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.payment.CreateHostedCheckoutCommand.Line;
import ph.quickdish.api.payment.PaymentGatewayException.Kind;
import ph.quickdish.api.payment.PaymentProperties.PayMongo;
import ph.quickdish.api.payment.PaymentProperties.Reservation;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;
import ph.quickdish.api.tenant.PaymentGatewayCredential;

/**
 * The PayMongo adapter against a stubbed PayMongo: the exact request (credentials, headers and body), the tenant's own
 * key and methods, the idempotency key, response validation, failure classification and what may appear in logs.
 */
@ExtendWith(OutputCaptureExtension.class)
class PayMongoGatewayTest {

    private static final String PATH = "/v2/checkout_sessions";
    private static final String SECRET_A = "sk_test_AAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String SECRET_B = "sk_test_BBBBBBBBBBBBBBBBBBBBBBBBBBBB";
    private static final String PROVIDER_MARKER = "provider-body-marker-4f1c";
    private static final String CHECKOUT_URL = "https://checkout.paymongo.com/cs_AbCdEf1234567890#c2VjcmV0LWZyYWdtZW50";
    private static final TenantId CASA = new TenantId(UUID.fromString("11111111-1111-4111-8111-111111111111"));
    private static final TenantId AZUL = new TenantId(UUID.fromString("22222222-2222-4222-8222-222222222222"));
    private static final UUID ORDER_ID = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID PUBLIC_ID = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");

    private WireMockServer provider;
    private PaymentCredentialService credentials;
    private PayMongoGateway gateway;

    @BeforeEach
    void start() {
        provider = new WireMockServer(options().dynamicPort());
        provider.start();
        credentials = mock(PaymentCredentialService.class);
        when(credentials.findForCheckout(CASA.value(), PaymentEnvironment.TEST)).thenReturn(Optional.of(
                new PaymentGatewayCredential(CASA.value(), PaymentEnvironment.TEST, SECRET_A,
                        List.of("card", "gcash", "paymaya", "qrph"))));
        when(credentials.findForCheckout(AZUL.value(), PaymentEnvironment.TEST)).thenReturn(Optional.of(
                new PaymentGatewayCredential(AZUL.value(), PaymentEnvironment.TEST, SECRET_B,
                        List.of("gcash", "qrph"))));
        gateway = new PayMongoGateway(credentials, new PaymentProperties(PaymentEnvironment.TEST,
                new PayMongo("http://localhost:" + provider.port(), Duration.ofSeconds(2), Duration.ofMillis(1500)),
                Reservation.defaults(), PaymentProperties.Fake.none()));
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(created(CHECKOUT_URL, "cs_AbCdEf1234567890")));
    }

    @AfterEach
    void stop() {
        provider.stop();
    }

    // ----------------------------------------------------------------------------------- request contract

    @Test
    void sendsTheDocumentedRequestAuthenticatedWithTheTenantsSecretKey() {
        HostedCheckoutSession session = gateway.createHostedCheckout(command(CASA, ORDER_ID));

        assertThat(session.providerSessionId()).isEqualTo("cs_AbCdEf1234567890");
        assertThat(session.checkoutUrl()).isEqualTo(CHECKOUT_URL);
        assertThat(session.expiresAt()).isNull();
        LoggedRequest request = onlyRequest();
        // HTTP Basic: the secret key is the username, the password is empty.
        assertThat(request.getHeader("Authorization"))
                .isEqualTo("Basic " + Base64.getEncoder().encodeToString((SECRET_A + ":").getBytes(StandardCharsets.UTF_8)));
        assertThat(request.getHeader("Content-Type")).startsWith("application/json");
        assertThat(request.getHeader("Idempotency-Key")).isEqualTo("quickdish:checkout:" + ORDER_ID);
        provider.verify(postRequestedFor(urlEqualTo(PATH)).withRequestBody(equalToJson("""
                {"data":{"attributes":{
                  "line_items":[
                    {"name":"Sisig","description":"Garlic rice, Egg","amount":22000,"currency":"PHP","quantity":2},
                    {"name":"Adobo","amount":15000,"currency":"PHP","quantity":1}],
                  "payment_method_types":["card","gcash","paymaya","qrph"],
                  "reference_number":"20260323-0007",
                  "success_url":"https://order.quickdish.test/order/%1$s/return?outcome=success",
                  "cancel_url":"https://order.quickdish.test/order/%1$s/return?outcome=cancelled",
                  "pass_on_fees":false,
                  "send_email_receipt":false,
                  "metadata":{"order_id":"%2$s","restaurant_id":"%3$s"}}}}
                """.formatted(PUBLIC_ID, ORDER_ID, CASA.value()), false, false)));
    }

    @Test
    void amountsAreIntegerCentavosNeverDecimals() {
        gateway.createHostedCheckout(command(CASA, ORDER_ID));

        String body = onlyRequest().getBodyAsString();
        assertThat(body).contains("\"amount\":22000").contains("\"amount\":15000").doesNotContain("220.0")
                .doesNotContain("22000.0").contains("\"quantity\":2");
    }

    @Test
    void eachTenantsRequestUsesOnlyThatTenantsKeyAndMethods() {
        gateway.createHostedCheckout(command(CASA, ORDER_ID));
        UUID azulOrder = UUID.randomUUID();
        gateway.createHostedCheckout(command(AZUL, azulOrder));

        List<LoggedRequest> requests = provider.findAll(postRequestedFor(urlEqualTo(PATH)));
        assertThat(requests).hasSize(2);
        LoggedRequest casa = requests.get(0);
        LoggedRequest azul = requests.get(1);
        assertThat(casa.getHeader("Authorization")).isEqualTo(basicValue(SECRET_A));
        assertThat(azul.getHeader("Authorization")).isEqualTo(basicValue(SECRET_B));
        assertThat(casa.getBodyAsString()).contains(CASA.value().toString()).doesNotContain(AZUL.value().toString());
        assertThat(azul.getBodyAsString()).contains(AZUL.value().toString()).doesNotContain(CASA.value().toString());
        assertThat(azul.getBodyAsString()).contains("\"payment_method_types\":[\"gcash\",\"qrph\"]");
        assertThat(casa.getBodyAsString()).contains("\"payment_method_types\":[\"card\",\"gcash\",\"paymaya\",\"qrph\"]");
        verify(credentials).findForCheckout(CASA.value(), PaymentEnvironment.TEST);
        verify(credentials).findForCheckout(AZUL.value(), PaymentEnvironment.TEST);
    }

    @Test
    void theEnvironmentOfTheCommandSelectsTheCredentialSet() {
        when(credentials.findForCheckout(CASA.value(), PaymentEnvironment.LIVE)).thenReturn(Optional.of(
                new PaymentGatewayCredential(CASA.value(), PaymentEnvironment.LIVE, "sk_live_CCCCCCCCCCCCCCCCCCCCCCCC",
                        List.of("card"))));

        gateway.createHostedCheckout(command(CASA, ORDER_ID, PaymentEnvironment.LIVE));

        assertThat(onlyRequest().getHeader("Authorization")).isEqualTo(basicValue("sk_live_CCCCCCCCCCCCCCCCCCCCCCCC"));
        assertThat(onlyRequest().getBodyAsString()).contains("\"payment_method_types\":[\"card\"]");
    }

    @Test
    void everyRetryOfOneOrderCarriesTheSameDeterministicIdempotencyKey() {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(503)));
        assertThatThrownBy(() -> gateway.createHostedCheckout(command(CASA, ORDER_ID)))
                .isInstanceOf(PaymentGatewayException.class);
        provider.resetAll();
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(created(CHECKOUT_URL, "cs_AbCdEf1234567890")));
        gateway.createHostedCheckout(command(CASA, ORDER_ID));
        gateway.createHostedCheckout(command(CASA, ORDER_ID));
        UUID other = UUID.randomUUID();
        gateway.createHostedCheckout(command(CASA, other));

        List<LoggedRequest> requests = provider.findAll(postRequestedFor(urlEqualTo(PATH)));
        assertThat(requests).extracting(r -> r.getHeader("Idempotency-Key"))
                .containsExactly("quickdish:checkout:" + ORDER_ID, "quickdish:checkout:" + ORDER_ID,
                        "quickdish:checkout:" + other);
    }

    // ---------------------------------------------------------------------------------- response validation

    @ParameterizedTest
    @ValueSource(strings = {
            "http://checkout.paymongo.com/cs_AbCdEf1234567890",
            "https://checkout.paymongo.com.evil.example/cs_AbCdEf1234567890",
            "https://evil.example/checkout.paymongo.com",
            "https://checkout.paymongo.com@evil.example/cs_AbCdEf1234567890",
            "https://user:pass@checkout.paymongo.com/cs_AbCdEf1234567890",
            "https://checkout.paymongo.com:8443/cs_AbCdEf1234567890",
            "https://api.paymongo.com/cs_AbCdEf1234567890",
            "https://paymongo.com/cs_AbCdEf1234567890",
            "http://localhost:3000/fake-checkout/cs_AbCdEf1234567890",
            "http://127.0.0.1:3000/cs_AbCdEf1234567890",
            "http://[::1]:3000/cs_AbCdEf1234567890",
            "https://localhost/cs_AbCdEf1234567890",
            "https://127.0.0.1/cs_AbCdEf1234567890",
            "https://sub.checkout.paymongo.com/cs_AbCdEf1234567890",
            "javascript:alert(1)",
            "//checkout.paymongo.com/cs_AbCdEf1234567890",
            "/cs_AbCdEf1234567890",
            "https://checkout.paymongo.com/ bad",
            "",
            "not a url"})
    void aCheckoutUrlThatIsNotHttpsOnTheApprovedHostIsRefused(String url) {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(created(url, "cs_AbCdEf1234567890")));

        assertThatThrownBy(() -> gateway.createHostedCheckout(command(CASA, ORDER_ID)))
                .isInstanceOfSatisfying(PaymentGatewayException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.REJECTED);
                    assertThat(e.getMessage()).doesNotContain(url.isEmpty() ? "\u0000" : url);
                });
    }

    @Test
    void theApprovedHostMatchIsCaseInsensitiveAndAcceptsTheDefaultPort() {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(
                created("HTTPS://Checkout.PayMongo.com:443/cs_AbCdEf1234567890#frag", "cs_AbCdEf1234567890")));

        assertThat(gateway.createHostedCheckout(command(CASA, ORDER_ID)).checkoutUrl())
                .startsWith("HTTPS://Checkout.PayMongo.com:443/");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "x", "pi_AbCdEf1234567890", "cs_", "cs_has space", "cs_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void aSessionIdThatIsNotACheckoutSessionIsRefused(String id) {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(created(CHECKOUT_URL, id)));

        assertThatThrownBy(() -> gateway.createHostedCheckout(command(CASA, ORDER_ID)))
                .isInstanceOfSatisfying(PaymentGatewayException.class,
                        e -> assertThat(e.kind()).isEqualTo(Kind.REJECTED));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "[]", "{}", "{\"data\":{}}", "{\"data\":{\"id\":\"cs_AbCdEf1234567890\"}}",
            "{\"data\":{\"id\":123,\"attributes\":{\"checkout_url\":5}}}"})
    void aSuccessBodyThatCannotBeReadIsRetryableBecauseASessionMayExist(String body) {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(200).withBody(body)));

        assertThatThrownBy(() -> gateway.createHostedCheckout(command(CASA, ORDER_ID)))
                .isInstanceOfSatisfying(PaymentGatewayException.class,
                        e -> assertThat(e.kind()).isEqualTo(Kind.RETRYABLE));
    }

    // ------------------------------------------------------------------------------------------- failures

    @Test
    void aTimeoutIsRetryable() {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(
                created(CHECKOUT_URL, "cs_AbCdEf1234567890").withFixedDelay(3_500)));

        assertThatThrownBy(() -> gateway.createHostedCheckout(command(CASA, ORDER_ID)))
                .isInstanceOfSatisfying(PaymentGatewayException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.RETRYABLE);
                    assertThat(e.failureCode()).isEqualTo("TIMEOUT");
                });
    }

    @Test
    void aDroppedConnectionIsRetryable() {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThatThrownBy(() -> gateway.createHostedCheckout(command(CASA, ORDER_ID)))
                .isInstanceOfSatisfying(PaymentGatewayException.class,
                        e -> assertThat(e.kind()).isEqualTo(Kind.RETRYABLE));
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 409, 429, 500, 502, 503, 504})
    void serverErrorsAndBusyAnswersAreRetryable(int status) {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(status).withBody(PROVIDER_MARKER)));

        assertThatThrownBy(() -> gateway.createHostedCheckout(command(CASA, ORDER_ID)))
                .isInstanceOfSatisfying(PaymentGatewayException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.RETRYABLE);
                    assertThat(e.failureCode()).isEqualTo("HTTP_" + status);
                    assertThat(e.getMessage()).doesNotContain(PROVIDER_MARKER);
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 402, 403, 404, 422})
    void clientErrorsAreRejectedWithASafeMessage(int status) {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(status)
                .withBody("{\"errors\":[{\"detail\":\"" + PROVIDER_MARKER + " " + SECRET_A + "\"}]}")));

        assertThatThrownBy(() -> gateway.createHostedCheckout(command(CASA, ORDER_ID)))
                .isInstanceOfSatisfying(PaymentGatewayException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.REJECTED);
                    assertThat(e.failureCode()).isEqualTo("HTTP_" + status);
                    assertThat(e.getMessage()).doesNotContain(PROVIDER_MARKER).doesNotContain(SECRET_A);
                    assertThat(e.toString()).doesNotContain(PROVIDER_MARKER).doesNotContain(SECRET_A);
                    assertThat(e.getCause()).isNull();
                });
    }

    @Test
    void redirectsAreNeverFollowedSoTheKeyCannotBeForwarded() {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(307)
                .withHeader("Location", "http://localhost:" + provider.port() + "/elsewhere")));
        provider.stubFor(post(urlEqualTo("/elsewhere")).willReturn(created(CHECKOUT_URL, "cs_AbCdEf1234567890")));

        assertThatThrownBy(() -> gateway.createHostedCheckout(command(CASA, ORDER_ID)))
                .isInstanceOfSatisfying(PaymentGatewayException.class,
                        e -> assertThat(e.kind()).isEqualTo(Kind.REJECTED));
        provider.verify(0, postRequestedFor(urlEqualTo("/elsewhere")));
    }

    @Test
    void aRestaurantWithoutCredentialsIsRejectedWithoutCallingTheProvider() {
        TenantId stranger = new TenantId(UUID.randomUUID());
        when(credentials.findForCheckout(eq(stranger.value()), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> gateway.createHostedCheckout(command(stranger, ORDER_ID)))
                .isInstanceOfSatisfying(PaymentGatewayException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.REJECTED);
                    assertThat(e.failureCode()).isEqualTo("NO_CREDENTIALS");
                });
        provider.verify(0, postRequestedFor(urlEqualTo(PATH)));
    }

    // ------------------------------------------------------------------------------------------ redaction

    @Test
    void secretsAndProviderPayloadsNeverReachTheLogsOrExceptionText(CapturedOutput output) {
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(aResponse().withStatus(401)
                .withBody("{\"errors\":[{\"detail\":\"" + PROVIDER_MARKER + "\"}]}")));
        PaymentGatewayException rejected = (PaymentGatewayException) assertThatThrownBy(
                () -> gateway.createHostedCheckout(command(CASA, ORDER_ID))).actual();
        provider.stubFor(post(urlEqualTo(PATH)).willReturn(created(CHECKOUT_URL, "cs_AbCdEf1234567890")));
        HostedCheckoutSession session = gateway.createHostedCheckout(command(CASA, ORDER_ID));

        String everything = output.getAll() + rejected + rejected.getMessage() + session;
        assertThat(everything).doesNotContain(SECRET_A).doesNotContain(basicValue(SECRET_A))
                .doesNotContain(Base64.getEncoder().encodeToString(SECRET_A.getBytes(StandardCharsets.UTF_8)))
                .doesNotContain(PROVIDER_MARKER).doesNotContain("c2VjcmV0LWZyYWdtZW50").doesNotContain("Basic ");
    }

    @Test
    void theCredentialAndTheCommandsStringFormsHideSecretsAndCustomerData() {
        PaymentGatewayCredential credential = new PaymentGatewayCredential(CASA.value(), PaymentEnvironment.TEST,
                SECRET_A, List.of("card"));
        assertThat(credential.toString()).doesNotContain(SECRET_A).contains("redacted");
        assertThat(new HostedCheckoutSession("cs_AbCdEf1234567890", CHECKOUT_URL, null).toString())
                .doesNotContain("c2VjcmV0LWZyYWdtZW50");
    }

    // ----------------------------------------------------------------------------------- command and config

    @Test
    void aCommandWhoseLinesDoNotAddUpToTheTotalCannotBeBuilt() {
        assertThatThrownBy(() -> new CreateHostedCheckoutCommand(CASA, PaymentEnvironment.TEST, ORDER_ID, PUBLIC_ID,
                "20260323-0007", 59_001, lines(), "https://order.quickdish.test/s", "https://order.quickdish.test/c"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CreateHostedCheckoutCommand(CASA, PaymentEnvironment.TEST, ORDER_ID, PUBLIC_ID,
                "20260323-0007", 0, List.of(), "https://order.quickdish.test/s", "https://order.quickdish.test/c"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---------------------------------------------------------------------------------------------- helpers

    private LoggedRequest onlyRequest() {
        List<LoggedRequest> requests = provider.findAll(postRequestedFor(urlEqualTo(PATH)));
        assertThat(requests).hasSize(1);
        return requests.get(0);
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder created(String url, String id) {
        String body = "{\"data\":{\"id\":\"%s\",\"type\":\"checkout_session\",\"attributes\":{\"checkout_url\":\"%s\","
                + "\"livemode\":false,\"created_at\":1767225600,\"updated_at\":1767225600}}}";
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody(body.formatted(id, url));
    }

    private static List<Line> lines() {
        return List.of(new Line("Sisig", "Garlic rice, Egg", 22_000, 2), new Line("Adobo", null, 15_000, 1));
    }

    private static CreateHostedCheckoutCommand command(TenantId tenant, UUID orderId) {
        return command(tenant, orderId, PaymentEnvironment.TEST);
    }

    private static CreateHostedCheckoutCommand command(TenantId tenant, UUID orderId, PaymentEnvironment environment) {
        return new CreateHostedCheckoutCommand(tenant, environment, orderId, PUBLIC_ID, "20260323-0007", 59_000,
                lines(), "https://order.quickdish.test/order/" + PUBLIC_ID + "/return?outcome=success",
                "https://order.quickdish.test/order/" + PUBLIC_ID + "/return?outcome=cancelled");
    }

    private static String basicValue(String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((secret + ":").getBytes(StandardCharsets.UTF_8));
    }

}
