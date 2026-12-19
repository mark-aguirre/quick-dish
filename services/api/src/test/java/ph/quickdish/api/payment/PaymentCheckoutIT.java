package ph.quickdish.api.payment;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.PublicRateLimitFilter;
import ph.quickdish.api.diningtable.SceneToken;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.ordering.PayableOrder;
import ph.quickdish.api.ordering.PayableOrderService;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;
import ph.quickdish.api.tenant.StorePaymentCredentialsCommand;

/**
 * Starting a checkout against a real PostgreSQL and a stubbed PayMongo, through the public HTTP route: the order and
 * its single payment exist before the provider is called, retries and concurrent callers share one provider session,
 * every failure is classified and safe, and nothing a pending payment does can release an order.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
// Every request in this class comes from the loopback address, so the whole class looks like one diner to
// RateLimitFilter and starts more checkouts per minute than the public-write budget allows. A real diner is
// keyed on their own address, so the budget is not what this class is about; RateLimitIT asserts it instead.
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class PaymentCheckoutIT {

    private static final String PATH = "/v2/checkout_sessions";
    private static final String KEY_CASA = "sk_test_CasaVerdeSecretKey00000001";
    private static final String KEY_AZUL = "sk_test_CasaAzulSecretKey000000002";
    private static final String WEBHOOK_SECRET = "whsec_WebhookSecretMarker9";
    private static final String PROVIDER_MARKER = "provider-error-marker-77e1";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    static final WireMockServer PROVIDER = new WireMockServer(
            options().dynamicPort().extensions(new IdempotentCheckoutSessions()));

    static {
        PROVIDER.start();
    }

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) {
        registry.add("quickdish.payment.paymongo.base-url", () -> "http://localhost:" + PROVIDER.port());
        registry.add("quickdish.payment.paymongo.read-timeout", () -> "1500ms");
        registry.add("quickdish.payment.reservation.lease", () -> "20s");
        registry.add("quickdish.payment.reservation.poll-interval", () -> "25ms");
        registry.add("quickdish.payment.reservation.max-wait", () -> "3s");
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.stop();
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SceneTokenService scenes;
    @Autowired
    private PaymentCredentialService credentials;
    @Autowired
    private PayableOrderService payableOrders;
    @Autowired
    private PaymentStore store;
    @Autowired
    private PublicRateLimitFilter rateLimit;
    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private UUID casaId;
    private UUID azulId;
    private String casaScene;
    private String azulScene;
    private UUID sisig;
    private UUID adobo;
    private UUID garlic;
    private UUID egg;
    private UUID azulDish;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        PROVIDER.resetAll();
        PROVIDER.stubFor(defaultSession());
        rateLimit.reset();
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
        casaScene = table(casaId, "Table 7");
        azulScene = table(azulId, "Table 1");
        credentials.store(new StorePaymentCredentialsCommand(casaId, "TEST", KEY_CASA, "hook_casa123", WEBHOOK_SECRET,
                List.of("card", "gcash", "paymaya", "qrph")));
        credentials.store(new StorePaymentCredentialsCommand(azulId, "TEST", KEY_AZUL, "hook_azul123", WEBHOOK_SECRET,
                List.of("qrph", "gcash")));
        UUID mains = category(casaId, "Mains");
        sisig = product(casaId, mains, "Sisig", 18_000);
        adobo = product(casaId, mains, "Adobo", 15_000);
        UUID riceGroup = group(casaId, sisig, "Rice", 1, 1);
        option(casaId, riceGroup, "Plain", 0);
        garlic = option(casaId, riceGroup, "Garlic", 2_500);
        UUID extras = group(casaId, sisig, "Extras", 0, 2);
        egg = option(casaId, extras, "Egg", 1_500);
        azulDish = product(azulId, category(azulId, "Mains"), "Pancit", 9_000);
    }

    // ------------------------------------------------------------------------------------------- happy path

    @Test
    void startCreatesTheOrderAndAPendingPaymentThenReturnsOnlyTheCheckoutStart(CapturedOutput output) {
        Response response = checkout(casaScene, "req-1", item(sisig, 2, "extra spicy", garlic, egg),
                item(adobo, 1, null));

        assertThat(response.status()).isEqualTo(201);
        assertThat(response.header("Cache-Control")).contains("no-store");
        Map<String, Object> body = response.json("$");
        assertThat(body.keySet()).containsExactlyInAnyOrder("state", "orderPublicId", "orderAccessToken",
                "checkoutUrl", "amountCentavos", "currency", "calculation");
        assertThat(body.get("state")).isEqualTo("READY_FOR_PAYMENT");
        assertThat(body.get("amountCentavos")).isEqualTo(59_000);
        assertThat(body.get("currency")).isEqualTo("PHP");
        assertThat((String) body.get("orderAccessToken")).matches("^[A-Za-z0-9_-]{43}$");
        String publicId = (String) body.get("orderPublicId");
        String sessionId = IdempotentCheckoutSessions.sessionIdFor("quickdish:checkout:" + orderId(publicId));
        assertThat(body.get("checkoutUrl")).isEqualTo(IdempotentCheckoutSessions.checkoutUrlFor(sessionId));
        // No merchant credential, provider payload or internal id reaches the caller.
        assertThat(response.body()).doesNotContain(KEY_CASA).doesNotContain(WEBHOOK_SECRET)
                .doesNotContain("PROVIDERSECRETMARKER").doesNotContain(casaId.toString())
                .doesNotContain(orderId(publicId).toString());

        Map<String, Object> payment = onlyPayment();
        assertThat(payment.get("status")).isEqualTo("PENDING");
        assertThat(payment.get("provider")).isEqualTo("PAYMONGO");
        assertThat(payment.get("environment")).isEqualTo("TEST");
        assertThat(payment.get("provider_session_id")).isEqualTo(sessionId);
        assertThat(((Number) payment.get("amount_centavos")).longValue()).isEqualTo(59_000L);
        assertThat(payment.get("currency")).isEqualTo("PHP");
        assertThat(payment.get("restaurant_id")).isEqualTo(casaId);
        assertThat(payment.get("order_id")).isEqualTo(orderId(publicId));
        assertThat(((Number) payment.get("attempt_count")).intValue()).isEqualTo(1);
        assertThat(payment.get("lease_expires_at")).isNull();
        assertThat(payment.get("last_failure_code")).isNull();
        assertThat(payment.get("checkout_url")).isEqualTo(body.get("checkoutUrl"));
        // A pending payment never touches the order: still unpaid, same version, one timeline entry.
        assertThat(jdbc.queryForObject("select status from orders where public_id = ?::uuid", String.class, publicId))
                .isEqualTo("AWAITING_PAYMENT");
        assertThat(jdbc.queryForObject("select version from orders where public_id = ?::uuid", Long.class, publicId))
                .isZero();
        assertThat(jdbc.queryForList("select status from order_status_events where order_id = ?", String.class,
                orderId(publicId))).containsExactly("AWAITING_PAYMENT");
        assertThat(output.getAll()).doesNotContain(KEY_CASA).doesNotContain(WEBHOOK_SECRET)
                .doesNotContain((String) body.get("orderAccessToken")).doesNotContain("a2V5LWZyYWdtZW50")
                .doesNotContain("PROVIDERSECRETMARKER");
    }

    @Test
    void statutoryClaimWaitsForVerificationWithoutCreatingAPaymentOrCallingProvider(CapturedOutput output) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientRequestId", key("claim-1").toString());
        body.put("items", List.of(item(adobo, 1, null)));
        body.put("statutoryClaim", Map.of(
                "type", "PWD",
                "customerName", "Maria Santos",
                "idType", "PWD_ID",
                "idReference", "PWD-12345678"));

        Response response = httpPost("/api/public/v1/tables/" + casaScene + "/checkout",
                JSON.writeValueAsString(body), Map.of("Content-Type", "application/json"));

        assertThat(response.status()).isEqualTo(201);
        assertThat(response.<String>json("$.state")).isEqualTo("AWAITING_VERIFICATION");
        assertThat((Object) response.json("$.checkoutUrl")).isNull();
        assertThat(response.<Number>json("$.calculation.grossCentavos").longValue()).isEqualTo(15_000L);
        assertThat(providerRequests()).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from statutory_claims", Integer.class)).isEqualTo(1);
        assertThat(output.getAll()).doesNotContain("PWD-12345678");
        assertThat(response.body()).doesNotContain("PWD-12345678");
    }

    @Test
    void theProviderReceivesTheServerPricedOrderWithTheTenantsKeyAndTheDocumentedOptions() {
        Response response = checkout(casaScene, "req-1", item(sisig, 2, "extra spicy", garlic, egg),
                item(adobo, 1, null));

        LoggedRequest request = onlyProviderRequest();
        UUID orderId = orderId(response.json("$.orderPublicId"));
        assertThat(request.getHeader("Authorization")).isEqualTo(basic(KEY_CASA));
        assertThat(request.getHeader("Idempotency-Key")).isEqualTo("quickdish:checkout:" + orderId);
        String json = request.getBodyAsString();
        assertThat(JsonPath.<Integer>read(json, "$.data.attributes.line_items[0].amount")).isEqualTo(22_000);
        assertThat(JsonPath.<Integer>read(json, "$.data.attributes.line_items[0].quantity")).isEqualTo(2);
        assertThat(JsonPath.<String>read(json, "$.data.attributes.line_items[0].name")).isEqualTo("Sisig");
        assertThat(JsonPath.<String>read(json, "$.data.attributes.line_items[0].description"))
                .isEqualTo("Garlic, Egg");
        assertThat(JsonPath.<Integer>read(json, "$.data.attributes.line_items[1].amount")).isEqualTo(15_000);
        assertThat(JsonPath.<List<String>>read(json, "$.data.attributes.line_items[*].currency"))
                .containsOnly("PHP");
        assertThat(JsonPath.<List<String>>read(json, "$.data.attributes.payment_method_types"))
                .containsExactly("card", "gcash", "paymaya", "qrph");
        assertThat(JsonPath.<String>read(json, "$.data.attributes.reference_number"))
                .isEqualTo(jdbc.queryForObject("select order_number from orders where id = ?", String.class, orderId));
        assertThat(JsonPath.<Boolean>read(json, "$.data.attributes.pass_on_fees")).isFalse();
        assertThat(JsonPath.<Boolean>read(json, "$.data.attributes.send_email_receipt")).isFalse();
        assertThat(JsonPath.<String>read(json, "$.data.attributes.metadata.order_id")).isEqualTo(orderId.toString());
        assertThat(JsonPath.<String>read(json, "$.data.attributes.metadata.restaurant_id"))
                .isEqualTo(casaId.toString());
        String publicId = response.json("$.orderPublicId");
        assertThat(JsonPath.<String>read(json, "$.data.attributes.success_url"))
                .isEqualTo("https://order.quickdish.test/order/" + publicId + "/return?outcome=success");
        assertThat(JsonPath.<String>read(json, "$.data.attributes.cancel_url"))
                .isEqualTo("https://order.quickdish.test/order/" + publicId + "/return?outcome=cancelled");
        // Nothing the client could choose, and no customer note or access token, goes to the provider.
        assertThat(json).doesNotContain("extra spicy").doesNotContain(response.<String>json("$.orderAccessToken"));
    }

    @Test
    void aRepeatReturnsTheSameTokenAndCheckoutUrlWithoutAnotherPaymentOrProviderCall() {
        Response first = checkout(casaScene, "req-1", item(sisig, 1, null, garlic));
        Response second = checkout(casaScene, "req-1", item(sisig, 1, null, garlic));

        assertThat(first.status()).isEqualTo(201);
        assertThat(second.status()).isEqualTo(200);
        assertThat(second.<String>json("$.orderAccessToken")).isEqualTo(first.<String>json("$.orderAccessToken"));
        assertThat(second.<String>json("$.checkoutUrl")).isEqualTo(first.<String>json("$.checkoutUrl"));
        assertThat(second.<String>json("$.orderPublicId")).isEqualTo(first.<String>json("$.orderPublicId"));
        assertThat(count("select count(*) from payments")).isEqualTo(1);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
        assertThat(providerRequests()).hasSize(1);
    }

    @Test
    void theSameKeyWithDifferentItemsIsRefusedAndStartsNoPayment() {
        checkout(casaScene, "req-1", item(adobo, 1, null));

        Response different = checkout(casaScene, "req-1", item(adobo, 2, null));

        assertThat(different.status()).isEqualTo(409);
        assertThat(count("select count(*) from payments")).isEqualTo(1);
        assertThat(providerRequests()).hasSize(1);
    }

    @Test
    void eachRestaurantsCheckoutUsesOnlyItsOwnKeyMethodsAndRows() {
        Response casa = checkout(casaScene, "req-1", item(adobo, 1, null));
        Response azul = checkout(azulScene, "req-1", item(azulDish, 1, null));

        assertThat(casa.status()).isEqualTo(201);
        assertThat(azul.status()).isEqualTo(201);
        List<LoggedRequest> requests = providerRequests();
        assertThat(requests).hasSize(2);
        LoggedRequest casaRequest = requestFor(requests, orderId(casa.json("$.orderPublicId")));
        LoggedRequest azulRequest = requestFor(requests, orderId(azul.json("$.orderPublicId")));
        assertThat(casaRequest.getHeader("Authorization")).isEqualTo(basic(KEY_CASA));
        assertThat(azulRequest.getHeader("Authorization")).isEqualTo(basic(KEY_AZUL));
        assertThat(JsonPath.<List<String>>read(azulRequest.getBodyAsString(), "$.data.attributes.payment_method_types"))
                .containsExactly("gcash", "qrph");
        assertThat(JsonPath.<String>read(azulRequest.getBodyAsString(), "$.data.attributes.metadata.restaurant_id"))
                .isEqualTo(azulId.toString());
        assertThat(JsonPath.<String>read(casaRequest.getBodyAsString(), "$.data.attributes.metadata.restaurant_id"))
                .isEqualTo(casaId.toString());
        assertThat(jdbc.queryForObject("select restaurant_id from payments where order_id = ?", UUID.class,
                orderId(casa.json("$.orderPublicId")))).isEqualTo(casaId);
        assertThat(jdbc.queryForObject("select restaurant_id from payments where order_id = ?", UUID.class,
                orderId(azul.json("$.orderPublicId")))).isEqualTo(azulId);
        assertThat(casa.body()).doesNotContain(KEY_AZUL);
        assertThat(azul.body()).doesNotContain(KEY_CASA);
    }

    // --------------------------------------------------------------------- the restaurant's chosen methods

    @Test
    void theProviderIsOfferedTheRestaurantsOwnChoiceNarrowedToWhatItsSetupSupports() {
        selectMethods(casaId, "gcash", "card");

        Response response = checkout(casaScene, "req-1", item(adobo, 1, null));

        assertThat(response.status()).as(response.body()).isEqualTo(201);
        assertThat(JsonPath.<List<String>>read(onlyProviderRequest().getBodyAsString(),
                "$.data.attributes.payment_method_types"))
                .as("the stored credentials stay the ceiling, in their own order").containsExactly("card", "gcash");
    }

    @Test
    void aChoiceWithNothingInCommonWithTheSetupIsIgnoredWithAWarningSoCheckoutStillWorks(CapturedOutput output) {
        // Casa's PayMongo setup has no 'paymaya'-only overlap problem, so the narrower tenant is used here:
        // Azul's credentials enable gcash and qrph, and it has chosen card alone.
        selectMethods(azulId, "card");

        Response response = checkout(azulScene, "req-1", item(azulDish, 1, null));

        assertThat(response.status()).as(response.body()).isEqualTo(201);
        assertThat(JsonPath.<List<String>>read(onlyProviderRequest().getBodyAsString(),
                "$.data.attributes.payment_method_types"))
                .as("an empty intersection would make the provider reject the session outright")
                .containsExactly("gcash", "qrph");
        assertThat(output.getAll()).contains("Restaurant payment-method selection ignored")
                .contains("selected=[card]").contains("supported=[gcash, qrph]");
        assertThat(output.getAll()).doesNotContain(KEY_AZUL);
    }

    @Test
    void aRestaurantThatChoseNothingIsOfferedEverythingItsSetupSupports() {
        Response response = checkout(azulScene, "req-1", item(azulDish, 1, null));

        assertThat(JsonPath.<List<String>>read(onlyProviderRequest().getBodyAsString(),
                "$.data.attributes.payment_method_types")).containsExactly("gcash", "qrph");
    }

    // ----------------------------------------------------------------------------- retries and idempotency

    @Test
    void aProviderTimeoutIsAnRetryable503AndTheRetryReusesTheKeyTheOrderAndThePayment(CapturedOutput output) {
        PROVIDER.stubFor(post(urlEqualTo(PATH)).atPriority(1).inScenario("flaky")
                .whenScenarioStateIs("Started").willSetStateTo("recovered")
                .willReturn(aResponse().withFixedDelay(3_500).withTransformers(IdempotentCheckoutSessions.NAME)));

        Response first = checkout(casaScene, "req-1", item(adobo, 1, null));

        assertThat(first.status()).isEqualTo(503);
        assertThat(first.header("Retry-After")).isNotEmpty();
        assertThat(first.body()).contains("service-unavailable").doesNotContain(KEY_CASA)
                .doesNotContain("PROVIDERSECRETMARKER");
        Map<String, Object> afterTimeout = onlyPayment();
        assertThat(afterTimeout.get("status")).isEqualTo("CREATING");
        assertThat(afterTimeout.get("provider_session_id")).isNull();
        assertThat(afterTimeout.get("last_failure_code")).isEqualTo("TIMEOUT");
        assertThat(afterTimeout.get("lease_expires_at")).isNull();
        UUID orderId = (UUID) afterTimeout.get("order_id");
        assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, orderId))
                .isEqualTo("AWAITING_PAYMENT");

        Response retry = checkout(casaScene, "req-1", item(adobo, 1, null));

        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.<String>json("$.checkoutUrl")).isEqualTo(IdempotentCheckoutSessions.checkoutUrlFor(
                IdempotentCheckoutSessions.sessionIdFor("quickdish:checkout:" + orderId)));
        assertThat(count("select count(*) from payments")).isEqualTo(1);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
        Map<String, Object> afterRetry = onlyPayment();
        assertThat(afterRetry.get("status")).isEqualTo("PENDING");
        assertThat(((Number) afterRetry.get("attempt_count")).intValue()).isEqualTo(2);
        assertThat(afterRetry.get("last_failure_code")).isNull();
        // Both provider calls carried the same deterministic idempotency key and the same tenant key.
        List<LoggedRequest> requests = providerRequests();
        assertThat(requests).hasSize(2);
        assertThat(requests).extracting(r -> r.getHeader("Idempotency-Key"))
                .containsOnly("quickdish:checkout:" + orderId);
        assertThat(requests).extracting(r -> r.getHeader("Authorization")).containsOnly(basic(KEY_CASA));
        assertThat(output.getAll()).doesNotContain(KEY_CASA).doesNotContain("PROVIDERSECRETMARKER");
    }

    @Test
    void aProvider5xxIsRetryableAndLeavesTheOrderPayable() {
        PROVIDER.stubFor(post(urlEqualTo(PATH)).atPriority(1)
                .willReturn(aResponse().withStatus(502).withBody(PROVIDER_MARKER)));

        Response response = checkout(casaScene, "req-1", item(adobo, 1, null));

        assertThat(response.status()).isEqualTo(503);
        assertThat(response.body()).doesNotContain(PROVIDER_MARKER);
        assertThat(onlyPayment().get("last_failure_code")).isEqualTo("HTTP_502");
        PROVIDER.resetAll();
        PROVIDER.stubFor(defaultSession());
        assertThat(checkout(casaScene, "req-1", item(adobo, 1, null)).status()).isEqualTo(200);
        assertThat(count("select count(*) from payments")).isEqualTo(1);
    }

    @Test
    void aProvider4xxIsASafe422TheOrderStaysPayableAndAFixedKeyThenWorks(CapturedOutput output) {
        PROVIDER.stubFor(post(urlEqualTo(PATH)).atPriority(1).willReturn(aResponse().withStatus(401)
                .withBody("{\"errors\":[{\"detail\":\"" + PROVIDER_MARKER + " " + KEY_CASA + "\"}]}")));

        Response rejected = checkout(casaScene, "req-1", item(adobo, 1, null));

        assertThat(rejected.status()).isEqualTo(422);
        assertThat(rejected.<String>json("$.detail")).isEqualTo(
                "Payment could not be started for this order. Ask the restaurant staff for help.");
        assertThat(rejected.body()).doesNotContain(PROVIDER_MARKER).doesNotContain(KEY_CASA);
        Map<String, Object> payment = onlyPayment();
        assertThat(payment.get("status")).isEqualTo("CREATING");
        assertThat(payment.get("provider_session_id")).isNull();
        assertThat(payment.get("last_failure_code")).isEqualTo("HTTP_401");
        assertThat(jdbc.queryForObject("select status from orders", String.class)).isEqualTo("AWAITING_PAYMENT");
        assertThat(output.getAll()).doesNotContain(PROVIDER_MARKER).doesNotContain(KEY_CASA);

        PROVIDER.resetAll();
        PROVIDER.stubFor(defaultSession());
        assertThat(checkout(casaScene, "req-1", item(adobo, 1, null)).status()).isEqualTo(200);
        assertThat(onlyPayment().get("status")).isEqualTo("PENDING");
    }

    @Test
    void anUnsafeCheckoutUrlFromTheProviderIsNeverStoredOrReturned() {
        PROVIDER.stubFor(post(urlEqualTo(PATH)).atPriority(1).willReturn(aResponse().withStatus(200).withBody(
                "{\"data\":{\"id\":\"cs_EvilSession00001\",\"attributes\":{\"checkout_url\":"
                        + "\"https://checkout.paymongo.com.evil.example/cs_EvilSession00001\"}}}")));

        Response response = checkout(casaScene, "req-1", item(adobo, 1, null));

        assertThat(response.status()).isEqualTo(422);
        assertThat(response.body()).doesNotContain("evil.example").doesNotContain("cs_EvilSession00001");
        Map<String, Object> payment = onlyPayment();
        assertThat(payment.get("status")).isEqualTo("CREATING");
        assertThat(payment.get("checkout_url")).isNull();
        assertThat(payment.get("provider_session_id")).isNull();
        assertThat(payment.get("last_failure_code")).isEqualTo("UNSAFE_RESPONSE");
    }

    @Test
    void aLocalOrPlainHttpCheckoutUrlFromPayMongoIsNeverStoredOrReturned() {
        for (String url : List.of("http://localhost:4173/fake-checkout/cs_LocalSession00001",
                "http://127.0.0.1:4173/cs_LocalSession00001", "https://localhost/cs_LocalSession00001")) {
            PROVIDER.resetAll();
            PROVIDER.stubFor(post(urlEqualTo(PATH)).atPriority(1).willReturn(aResponse().withStatus(200).withBody(
                    "{\"data\":{\"id\":\"cs_LocalSession00001\",\"attributes\":{\"checkout_url\":\"" + url + "\"}}}")));

            Response response = checkout(casaScene, "req-local", item(adobo, 1, null));

            assertThat(response.status()).as(url).isEqualTo(422);
            assertThat(response.body()).doesNotContain("localhost").doesNotContain("127.0.0.1");
            Map<String, Object> payment = onlyPayment();
            assertThat(payment.get("provider")).isEqualTo("PAYMONGO");
            assertThat(payment.get("status")).isEqualTo("CREATING");
            assertThat(payment.get("checkout_url")).isNull();
            assertThat(payment.get("last_failure_code")).isEqualTo("UNSAFE_RESPONSE");
        }
    }

    @Test
    void theDatabaseAcceptsOnlyThatProvidersCheckoutUrls() {
        checkout(casaScene, "req-1", item(adobo, 1, null));
        List<String> payMongoOk = List.of("https://checkout.paymongo.com/cs_AbCdEf1234567890#a2V5",
                "HTTPS://Checkout.PayMongo.com:443/cs_AbCdEf1234567890", "https://checkout.paymongo.com");
        List<String> payMongoRefused = List.of("http://localhost:3000/cs_AbCdEf1234567890",
                "http://127.0.0.1/cs_AbCdEf1234567890", "http://[::1]:3000/cs_AbCdEf1234567890",
                "https://localhost/cs_AbCdEf1234567890", "http://checkout.paymongo.com/cs_AbCdEf1234567890",
                "https://checkout.paymongo.com.evil.example/cs_AbCdEf1234567890",
                "https://checkout.paymongo.com@evil.example/cs_AbCdEf1234567890",
                "https://user@checkout.paymongo.com/cs_AbCdEf1234567890",
                "https://checkout.paymongo.com:8443/cs_AbCdEf1234567890", "https://evil.example/cs_AbCdEf1234567890",
                "https://checkout.paymongo.com/ cs");
        List<String> fakeOk = List.of("http://localhost:3000/fake-checkout/cs_AbCdEf1234567890",
                "http://127.0.0.1:4173/cs_AbCdEf1234567890", "http://[::1]:4173/cs_AbCdEf1234567890",
                "https://pay.example.com/cs_AbCdEf1234567890", "https://checkout.paymongo.com/cs_AbCdEf1234567890");
        List<String> fakeRefused = List.of("http://example.com/cs_AbCdEf1234567890",
                "http://localhost.evil.example/cs_AbCdEf1234567890", "http://user@localhost/cs_AbCdEf1234567890",
                "javascript:alert(1)", "ftp://localhost/cs_AbCdEf1234567890", "http://localhost/ cs");

        payMongoOk.forEach(url -> assertThat(storesSession("PAYMONGO", url)).as("PAYMONGO " + url).isTrue());
        payMongoRefused.forEach(url -> assertThat(storesSession("PAYMONGO", url)).as("PAYMONGO " + url).isFalse());
        fakeOk.forEach(url -> assertThat(storesSession("FAKE", url)).as("FAKE " + url).isTrue());
        fakeRefused.forEach(url -> assertThat(storesSession("FAKE", url)).as("FAKE " + url).isFalse());
        assertThat(storesSession("PAYMONGO", "http://localhost:3000/x"))
                .as("a row cannot become PAYMONGO while it holds a local URL").isFalse();
        jdbc.update("update payments set provider = 'FAKE', status = 'PENDING', "
                + "provider_session_id = 'cs_AbCdEf1234567890', checkout_url = 'http://localhost:3000/x'");
        assertThatThrownBy(() -> jdbc.update("update payments set provider = 'PAYMONGO'"))
                .as("switching a local FAKE row to PAYMONGO keeps the URL rule").isInstanceOf(DataAccessException.class);
    }

    @Test
    void aRestaurantWithoutCredentialsGetsA422AndNothingIsSentToTheProvider() {
        UUID bareId = restaurant("casa-bare", "Casa Bare");
        String bareScene = table(bareId, "Table 1");
        UUID dish = product(bareId, category(bareId, "Mains"), "Tapa", 12_000);

        Response response = checkout(bareScene, "req-1", item(dish, 1, null));

        assertThat(response.status()).isEqualTo(422);
        assertThat(providerRequests()).isEmpty();
        assertThat(onlyPayment().get("last_failure_code")).isEqualTo("NO_CREDENTIALS");
    }

    @Test
    void anOrderWithNothingToPayGetsNoPaymentAtAll() {
        UUID free = product(casaId, category(casaId, "Free"), "Water", 0);

        Response response = checkout(casaScene, "req-1", item(free, 1, null));

        assertThat(response.status()).isEqualTo(422);
        assertThat(providerRequests()).isEmpty();
        assertThat(count("select count(*) from payments")).isZero();
    }

    // ----------------------------------------------------------------------------------------- concurrency

    @Test
    void concurrentCallersOfOneOrderMakeOneProviderCallAndAllGetTheSameSession() throws Exception {
        PROVIDER.stubFor(post(urlEqualTo(PATH)).atPriority(1)
                .willReturn(aResponse().withFixedDelay(700).withTransformers(IdempotentCheckoutSessions.NAME)));

        List<Response> responses = runConcurrently(4, i -> () -> checkout(casaScene, "req-1", item(adobo, 1, null)));

        assertThat(responses).extracting(Response::status).containsOnly(200, 201);
        assertThat(responses.stream().filter(r -> r.status() == 201).count()).isEqualTo(1);
        assertThat(responses.stream().map(r -> r.<String>json("$.checkoutUrl")).distinct()).hasSize(1);
        assertThat(responses.stream().map(r -> r.<String>json("$.orderAccessToken")).distinct()).hasSize(1);
        assertThat(count("select count(*) from payments")).isEqualTo(1);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
        assertThat(providerRequests()).hasSize(1);
        assertThat(((Number) onlyPayment().get("attempt_count")).intValue()).isEqualTo(1);
    }

    @Test
    void concurrentCheckoutsWithDifferentKeysEachGetTheirOwnOrderPaymentAndIdempotencyKey() throws Exception {
        List<Response> responses = runConcurrently(4,
                i -> () -> checkout(casaScene, "req-" + i, item(adobo, 1, null)));

        assertThat(responses).extracting(Response::status).containsOnly(201);
        assertThat(count("select count(*) from payments")).isEqualTo(4);
        assertThat(providerRequests()).extracting(r -> r.getHeader("Idempotency-Key")).doesNotHaveDuplicates()
                .hasSize(4);
        assertThat(count("select count(distinct provider_session_id) from payments")).isEqualTo(4);
    }

    @Test
    void aCallerWaitsForALiveReservationThenAnswersTryAgainAndTakesOverOnceItLapses() {
        PROVIDER.stubFor(post(urlEqualTo(PATH)).atPriority(1).willReturn(aResponse().withStatus(500)));
        assertThat(checkout(casaScene, "req-1", item(adobo, 1, null)).status()).isEqualTo(503);
        PROVIDER.resetAll();
        PROVIDER.stubFor(defaultSession());
        // Another instance is mid-call (its lease is live and will not lapse during this test).
        jdbc.update("update payments set lease_expires_at = now() + interval '1 hour'");

        long started = System.nanoTime();
        Response waiting = checkout(casaScene, "req-1", item(adobo, 1, null));

        assertThat(waiting.status()).isEqualTo(503);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofSeconds(2));
        assertThat(providerRequests()).isEmpty(); // the waiter never called the provider
        // The holder crashed: its lease lapses and the next caller takes over, with the same idempotency key.
        jdbc.update("update payments set lease_expires_at = now() - interval '1 second'");

        Response takeover = checkout(casaScene, "req-1", item(adobo, 1, null));

        assertThat(takeover.status()).isEqualTo(200);
        assertThat(onlyPayment().get("status")).isEqualTo("PENDING");
        assertThat(providerRequests()).extracting(r -> r.getHeader("Idempotency-Key")).doesNotHaveDuplicates()
                .hasSize(1);
    }

    // ------------------------------------------------------------------------------- order and payment state

    @Test
    void anOrderThatIsNoLongerAwaitingPaymentNeverGetsAnotherSession() {
        Response first = checkout(casaScene, "req-1", item(adobo, 1, null));
        String publicId = first.json("$.orderPublicId");
        int calls = providerRequests().size();

        for (String status : List.of("NEW", "PAYMENT_FAILED", "ACCEPTED", "COMPLETED")) {
            jdbc.update("update orders set status = ? where public_id = ?::uuid", status, publicId);
            Response repeat = checkout(casaScene, "req-1", item(adobo, 1, null));
            assertThat(repeat.status()).as(status).isEqualTo(409);
            assertThat(repeat.body()).as(status).doesNotContain(first.<String>json("$.checkoutUrl"));
        }

        assertThat(providerRequests()).hasSize(calls);
        assertThat(count("select count(*) from payments")).isEqualTo(1);
    }

    @Test
    void aPaymentThatIsAlreadyPaidFailedOrExpiredGetsNoNewSession() {
        Response first = checkout(casaScene, "req-1", item(adobo, 1, null));
        assertThat(first.status()).isEqualTo(201);

        for (String status : List.of("PAID", "FAILED", "EXPIRED")) {
            // A paid payment records when it was paid (V8), as the webhook worker does.
            jdbc.update("update payments set status = ?, paid_at = case when ?::varchar = 'PAID' then now() end",
                    status, status);
            assertThat(checkout(casaScene, "req-1", item(adobo, 1, null)).status()).as(status).isEqualTo(409);
        }

        assertThat(providerRequests()).hasSize(1);
    }

    @Test
    void aPendingPaymentLeavesTheKitchenWithNothingToSee() {
        checkout(casaScene, "req-1", item(adobo, 1, null));

        assertThat(count("select count(*) from orders where status <> 'AWAITING_PAYMENT'")).isZero();
        assertThat(count("select count(*) from order_status_events where status <> 'AWAITING_PAYMENT'")).isZero();
    }

    // -------------------------------------------------------------------------------- tenant and constraints

    @Test
    void anotherRestaurantCanNeitherReadReserveNorCompleteAnOrdersPayment() {
        Response casa = checkout(casaScene, "req-1", item(adobo, 1, null));
        UUID casaOrder = orderId(casa.json("$.orderPublicId"));
        TenantId azul = new TenantId(azulId);
        TenantId casaTenant = new TenantId(casaId);

        assertThat(payableOrders.find(azul, casaOrder)).isEmpty();
        PayableOrder own = payableOrders.find(casaTenant, casaOrder).orElseThrow();
        assertThat(own.totalCentavos()).isEqualTo(15_000);
        assertThat(own.lines()).hasSize(1);
        assertThatThrownBy(() -> store.claim(azul, casaOrder, 15_000, "PAYMONGO", PaymentEnvironment.TEST,
                Duration.ofSeconds(30))).isInstanceOf(DataIntegrityViolationException.class);
        HostedCheckoutSession session = new HostedCheckoutSession("cs_ForeignSession001",
                "https://checkout.paymongo.com/cs_ForeignSession001", null);
        assertThatThrownBy(() -> store.complete(azul, casaOrder, session)).isInstanceOf(IllegalStateException.class);
        store.release(azul, casaOrder, "HTTP_400"); // a foreign release changes nothing

        Map<String, Object> payment = onlyPayment();
        assertThat(payment.get("status")).isEqualTo("PENDING");
        assertThat(payment.get("last_failure_code")).isNull();
        assertThat(payment.get("restaurant_id")).isEqualTo(casaId);
    }

    @Test
    void paymentRowsCannotBeOrphanedDuplicatedOrDeletedWithTheirOrderOrRestaurant() {
        Response response = checkout(casaScene, "req-1", item(adobo, 1, null));
        UUID orderId = orderId(response.json("$.orderPublicId"));

        assertThat(count("select count(*) from pg_constraint where conrelid = 'payments'::regclass "
                // The order and restaurant keys, plus the tab and share keys a tab payment is held by, plus the
                // three a counter sale adds: the cashier who took the cash, the drawer it went into and the
                // Z-read that closed the day over it. None of those rows may be deleted out from under a payment.
                + "and contype = 'f' and confdeltype = 'r'")).as("RESTRICT foreign keys").isEqualTo(7);
        assertThatThrownBy(() -> jdbc.update("delete from orders where id = ?", orderId))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("delete from restaurants where id = ?", casaId))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertPayment(casaId, orderId, "CREATING", null, null))
                .as("one payment per order").isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertPayment(azulId, orderId, "CREATING", null, null))
                .as("another restaurant's order").isInstanceOf(DataAccessException.class);
        jdbc.update("update payments set status = 'CREATING', provider_session_id = null, checkout_url = null");
        assertThatThrownBy(() -> jdbc.update(
                "update payments set provider_session_id = 'cs_NotAllowedHere01'")).as("CREATING holds no session")
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update payments set status = 'PENDING'"))
                .as("PENDING needs a session").isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update payments set status = 'PENDING', "
                + "provider_session_id = 'not-a-session', checkout_url = 'https://checkout.paymongo.com/x'"))
                .as("session id format").isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update payments set status = 'PENDING', "
                + "provider_session_id = 'cs_ValidSession0001', checkout_url = 'http://checkout.paymongo.com/x'"))
                .as("https only").isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update payments set amount_centavos = 0"))
                .as("positive amount").isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update payments set currency = 'USD'"))
                .as("PHP only").isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update payments set status = 'DONE'"))
                .as("known statuses").isInstanceOf(DataAccessException.class);
    }

    // -------------------------------------------------------------------------------- request and routing

    @Test
    void theBodyIsStrictAndAnInvalidRequestStartsNothing() {
        String valid = key("req-1").toString();
        String items = "[{\"productId\":\"" + adobo + "\",\"quantity\":1}]";
        List<String> bodies = List.of(
                "{\"clientRequestId\":\"" + valid + "\",\"items\":" + items + ",\"totalCentavos\":1}",
                "{\"clientRequestId\":\"" + valid + "\",\"items\":" + items + ",\"restaurantId\":\"" + azulId + "\"}",
                "{\"clientRequestId\":\"" + valid + "\",\"items\":[{\"productId\":\"" + adobo
                        + "\",\"quantity\":1,\"priceCentavos\":1}]}",
                "{\"clientRequestId\":\"" + valid.toUpperCase() + "\",\"items\":" + items + "}",
                "{\"clientRequestId\":\"short-key\",\"items\":" + items + "}",
                "{\"items\":" + items + "}",
                "{\"clientRequestId\":\"" + valid + "\"}",
                "{\"clientRequestId\":\"" + valid + "\",\"items\":[]}",
                "not json");

        for (String body : bodies) {
            Response response = httpPost("/api/public/v1/tables/" + casaScene + "/checkout", body,
                    Map.of("Content-Type", "application/json"));
            assertThat(response.status()).as(body).isEqualTo(400);
            assertThat(response.header("Content-Type")).as(body).startsWith("application/problem+json");
        }
        assertThat(httpPost("/api/public/v1/tables/" + casaScene + "/checkout", "x=1",
                Map.of("Content-Type", "text/plain")).status()).isEqualTo(415);
        assertThat(count("select count(*) from orders")).isZero();
        assertThat(count("select count(*) from payments")).isZero();
        assertThat(providerRequests()).isEmpty();
    }

    @Test
    void anUnusableSceneIsTheSameNonDisclosing404AndIsRateLimited() {
        for (String scene : List.of("A".repeat(32), "short", azulScene.substring(0, 31) + (azulScene.charAt(31) == 'A' ? 'B' : 'A'))) {
            Response response = checkout(scene, "req-1", item(adobo, 1, null));
            assertThat(response.status()).as(scene).isEqualTo(404);
            assertThat(response.<String>json("$.detail")).isEqualTo("The requested resource was not found.");
        }
        for (int i = 0; i < 5; i++) {
            checkout("B".repeat(32), "req-1", item(adobo, 1, null));
        }
        // The same token again is throttled, exactly like the menu routes.
        assertThat(checkout("B".repeat(32), "req-1", item(adobo, 1, null)).status()).isEqualTo(429);
        // A valid scene is not affected by another token's failures.
        assertThat(checkout(casaScene, "req-1", item(adobo, 1, null)).status()).isEqualTo(201);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
        assertThat(providerRequests()).hasSize(1);
    }

    @Test
    void onlyTheExactPostRouteIsPublicAndTheOtherPublicRulesAreUnchanged() {
        String base = "/api/public/v1/tables/" + casaScene;
        String body = "{}";
        Map<String, String> json = Map.of("Content-Type", "application/json");

        assertThat(send("GET", base + "/checkout", null, Map.of()).status()).isEqualTo(401);
        assertThat(send("PUT", base + "/checkout", body, json).status()).isEqualTo(401);
        assertThat(send("DELETE", base + "/checkout", null, Map.of()).status()).isEqualTo(401);
        assertThat(send("POST", base + "/checkout/extra", body, json).status()).isEqualTo(401);
        assertThat(send("POST", "/api/public/v1/tables/checkout", body, json).status()).isEqualTo(401);
        assertThat(send("POST", base + "/menu", body, json).status()).isEqualTo(401);
        assertThat(send("POST", "/api/public/v1/orders/" + UUID.randomUUID(), body, json).status()).isEqualTo(401);
        assertThat(send("POST", "/api/public/v1/orders/" + UUID.randomUUID() + "/checkout", body, json).status())
                .isEqualTo(401);
        // Public GET rules unchanged: the menu is readable without a token, and an unknown order is a 404.
        assertThat(send("GET", base + "/menu", null, Map.of()).status()).isEqualTo(200);
        assertThat(send("GET", "/api/public/v1/orders/" + UUID.randomUUID(), null, Map.of()).status())
                .isEqualTo(404);
    }

    // ---------------------------------------------------------------------------------------------- helpers

    @SafeVarargs
    private Response checkout(String scene, String keyLabel, Map<String, Object>... items) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientRequestId", key(keyLabel).toString());
        body.put("items", List.of(items));
        return httpPost("/api/public/v1/tables/" + scene + "/checkout", JSON.writeValueAsString(body),
                Map.of("Content-Type", "application/json"));
    }

    @SafeVarargs
    private static Map<String, Object> item(UUID product, int quantity, String note, UUID... options) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("productId", product.toString());
        item.put("quantity", quantity);
        if (note != null) {
            item.put("note", note);
        }
        if (options.length > 0) {
            item.put("modifierOptionIds", java.util.Arrays.stream(options).map(UUID::toString).toList());
        }
        return item;
    }

    private Response httpPost(String path, String body, Map<String, String> headers) {
        return send("POST", path, body, headers);
    }

    private Response send(String method, String path, String body, Map<String, String> headers) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:%d%s".formatted(port, path)))
                .timeout(Duration.ofSeconds(30));
        headers.forEach(builder::header);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<byte[]> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            return new Response(response.statusCode(), new String(response.body(), StandardCharsets.UTF_8),
                    response.headers());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record Response(int status, String body, HttpHeaders headers) {

        String header(String name) {
            return headers.firstValue(name).orElse("");
        }

        <T> T json(String path) {
            return JsonPath.read(body, path);
        }
    }

    private static com.github.tomakehurst.wiremock.client.MappingBuilder defaultSession() {
        return post(urlEqualTo(PATH)).atPriority(10)
                .willReturn(aResponse().withTransformers(IdempotentCheckoutSessions.NAME));
    }

    private static List<LoggedRequest> providerRequests() {
        return PROVIDER.findAll(postRequestedFor(urlEqualTo(PATH)));
    }

    private static LoggedRequest onlyProviderRequest() {
        assertThat(providerRequests()).hasSize(1);
        return providerRequests().get(0);
    }

    private static LoggedRequest requestFor(List<LoggedRequest> requests, UUID orderId) {
        return requests.stream().filter(r -> ("quickdish:checkout:" + orderId).equals(r.getHeader("Idempotency-Key")))
                .findFirst().orElseThrow();
    }

    private static String basic(String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((secret + ":").getBytes(StandardCharsets.UTF_8));
    }

    private static UUID key(String label) {
        return UUID.nameUUIDFromBytes(label.getBytes(StandardCharsets.UTF_8));
    }

    private UUID orderId(String publicId) {
        return jdbc.queryForObject("select id from orders where public_id = ?::uuid", UUID.class, publicId);
    }

    /** The restaurant's own choice of payment methods, as its settings screen stores it. */
    private void selectMethods(UUID restaurantId, String... methods) {
        jdbc.update("update restaurants set enabled_payment_methods = ?::text[] where id = ?",
                "{" + String.join(",", methods) + "}", restaurantId);
    }

    private Map<String, Object> onlyPayment() {
        return jdbc.queryForMap("select * from payments");
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    /** Whether the database lets the only payment hold this provider's session with this checkout URL. */
    private boolean storesSession(String provider, String url) {
        jdbc.update("update payments set provider = 'PAYMONGO', status = 'CREATING', provider_session_id = null, "
                + "checkout_url = null");
        try {
            jdbc.update("update payments set provider = ?, status = 'PENDING', "
                    + "provider_session_id = 'cs_AbCdEf1234567890', checkout_url = ?", provider, url);
            return true;
        } catch (DataIntegrityViolationException e) {
            return false;
        }
    }

    private void insertPayment(UUID restaurantId, UUID orderId, String status, String sessionId, String url) {
        jdbc.update("insert into payments (id, restaurant_id, order_id, provider, environment, status, "
                + "amount_centavos, provider_session_id, checkout_url) values (?, ?, ?, 'PAYMONGO', 'TEST', ?, 100, ?, ?)",
                UUID.randomUUID(), restaurantId, orderId, status, sessionId, url);
    }

    private <T> List<T> runConcurrently(int threads, java.util.function.IntFunction<Callable<T>> work)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<T> task = work.apply(i);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.call();
                }));
            }
            ready.await();
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    /** A table with a real, resolvable scene token; returns the scene value. */
    private String table(UUID restaurantId, String label) {
        SceneToken token = scenes.issue();
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, scene_token_key_version, "
                + "scene_token_nonce, scene_token_ciphertext) values (?, ?, ?, ?, 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)",
                tableId, restaurantId, label, token.hash());
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, ordering_enabled, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext, "
                + "scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, ?, 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                UUID.randomUUID(), restaurantId, tableId, token.hash());
        return token.value();
    }

    private UUID category(UUID restaurantId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", id, restaurantId, name);
        return id;
    }

    private UUID product(UUID restaurantId, UUID categoryId, String name, long price) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, display_position, "
                + "available) values (?, ?, ?, ?, ?, 0, true)", id, restaurantId, categoryId, name, price);
        return id;
    }

    private UUID group(UUID restaurantId, UUID productId, String name, int min, int max) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into modifier_groups (id, restaurant_id, product_id, name, min_selections, "
                + "max_selections, display_position) values (?, ?, ?, ?, ?, ?, 0)",
                id, restaurantId, productId, name, min, max);
        return id;
    }

    private UUID option(UUID restaurantId, UUID groupId, String name, long delta) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into modifier_options (id, restaurant_id, group_id, name, price_delta_centavos, "
                + "display_position, available) values (?, ?, ?, ?, ?, 0, true)",
                id, restaurantId, groupId, name, delta);
        return id;
    }
}
