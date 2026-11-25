package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ph.quickdish.api.payment.WebhookTestSupport.BILLING_EMAIL;
import static ph.quickdish.api.payment.WebhookTestSupport.header;
import static ph.quickdish.api.payment.WebhookTestSupport.only;
import static ph.quickdish.api.payment.WebhookTestSupport.paidEvent;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.payment.WebhookTestSupport.ReleaseRecorder;
import ph.quickdish.api.payment.WebhookTestSupport.Response;
import ph.quickdish.api.payment.WebhookTestSupport.SeededOrder;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;
import ph.quickdish.api.tenant.StorePaymentCredentialsCommand;

/**
 * The verified webhook inbox and the exactly-once release of a paid order, over the real HTTP route and a real
 * PostgreSQL: a signed paid event is stored durably before the 200, a worker later turns the payment PAID and the order
 * NEW in one transaction, and forged, stale, wrong-mode, duplicate, concurrent, out-of-order and mismatching events
 * never release an order twice or release the wrong one.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class PayMongoWebhookIT {

    private static final String TEST_PATH = "/api/webhooks/paymongo/test";
    private static final String LIVE_PATH = "/api/webhooks/paymongo/live";
    private static final String JSON = "application/json";
    private static final String CASA_TEST_SECRET = "whsk_CasaTestWebhookSecret000001";
    private static final String CASA_LIVE_SECRET = "whsk_CasaLiveWebhookSecret000001";
    private static final String AZUL_TEST_SECRET = "whsk_AzulTestWebhookSecret000002";
    private static final String CASA_TEST_KEY = "sk_test_CasaTestSecretKey0000001";
    private static final String CASA_LIVE_KEY = "sk_live_CasaLiveSecretKey000001";
    private static final String AZUL_TEST_KEY = "sk_test_AzulTestSecretKey0000002";
    private static final String PAID = "PAID";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @DynamicPropertySource
    static void webhook(DynamicPropertyRegistry registry) {
        registry.add("quickdish.payment.webhook.worker.max-attempts", () -> "3");
        registry.add("quickdish.payment.webhook.worker.initial-backoff", () -> "30s");
        registry.add("quickdish.payment.webhook.worker.max-backoff", () -> "2m");
    }

    @TestConfiguration
    static class Recorders {
        @Bean
        ReleaseRecorder releaseRecorder() {
            return new ReleaseRecorder();
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SceneTokenService scenes;
    @Autowired
    private PaymentCredentialService credentials;
    @Autowired
    private PaymentWebhookWorker worker;
    @Autowired
    private ReleaseRecorder released;
    @Autowired
    private PaymentReconciliationJob reconciliation;
    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbcClient;
    @Autowired
    private WebhookInboxStore inboxStore;
    @Autowired
    private java.time.Clock clock;
    @MockitoSpyBean
    private PaymentSettlement settlement;
    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private UUID casaId;
    private UUID azulId;
    private UUID casaTable;
    private UUID azulTable;
    private int sequence;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        Mockito.reset(settlement);
        released.events.clear();
        released.failNext = false;
        sequence = 0;
        casaId = WebhookTestSupport.restaurant(jdbc, "casa-verde", "Casa Verde");
        azulId = WebhookTestSupport.restaurant(jdbc, "casa-azul", "Casa Azul");
        casaTable = WebhookTestSupport.table(jdbc, scenes, casaId, "Table 7");
        azulTable = WebhookTestSupport.table(jdbc, scenes, azulId, "Table 1");
        credentials.store(new StorePaymentCredentialsCommand(casaId, "TEST", CASA_TEST_KEY, "hook_casatest1",
                CASA_TEST_SECRET, List.of("card", "gcash")));
        credentials.store(new StorePaymentCredentialsCommand(casaId, "LIVE", CASA_LIVE_KEY, "hook_casalive1",
                CASA_LIVE_SECRET, List.of("card", "gcash")));
        credentials.store(new StorePaymentCredentialsCommand(azulId, "TEST", AZUL_TEST_KEY, "hook_azultest1",
                AZUL_TEST_SECRET, List.of("qrph")));
    }

    // ------------------------------------------------------------------------------------ the happy path

    @Test
    void aSignedPaidEventIsStoredBeforeThe200AndOnlyTheWorkerReleasesTheOrder() {
        SeededOrder order = casaOrder(59_000);
        byte[] body = paid("evt_Happy0000000000000001", order);

        Response response = deliver(TEST_PATH, body, CASA_TEST_SECRET);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).contains("accepted");
        // Durable before the acknowledgement, and nothing released by the request itself.
        Map<String, Object> row = only(inbox());
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(row.get("restaurant_id")).isEqualTo(casaId);
        assertThat(row.get("provider_event_id")).isEqualTo("evt_Happy0000000000000001");
        assertThat(row.get("provider_session_id")).isEqualTo(order.sessionId());
        assertThat(row.get("environment")).isEqualTo("TEST");
        assertThat(((Number) row.get("amount_centavos")).longValue()).isEqualTo(59_000L);
        assertThat(row.get("currency")).isEqualTo("PHP");
        assertThat(row.get("reference_number")).isEqualTo(order.orderNumber());
        assertThat(row.get("provider_payment_id")).isEqualTo("pay_Payment0000000001");
        assertThat(row.get("payload_sha256")).isEqualTo(WebhookTestSupport.sha256(body));
        assertThat(paymentStatus(order)).isEqualTo("PENDING");
        assertThat(orderStatus(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(released.events).isEmpty();

        assertThat(worker.drain()).isEqualTo(1);

        assertThat(paymentStatus(order)).isEqualTo(PAID);
        assertThat(orderStatus(order)).isEqualTo("NEW");
        assertThat(jdbc.queryForObject("select version from orders where id = ?", Long.class, order.orderId()))
                .isEqualTo(1L);
        assertThat(jdbc.queryForList("select status from order_status_events where order_id = ? order by sequence",
                String.class, order.orderId())).containsExactly("AWAITING_PAYMENT", "NEW");
        Map<String, Object> payment = only(jdbc.queryForList("select * from payments where order_id = ?",
                order.orderId()));
        assertThat(payment.get("paid_at")).isNotNull();
        assertThat(payment.get("provider_payment_id")).isEqualTo("pay_Payment0000000001");
        Map<String, Object> done = only(inbox());
        assertThat(done.get("status")).isEqualTo("PROCESSED");
        assertThat(done.get("result_code")).isEqualTo("RELEASED");
        assertThat(done.get("finished_at")).isNotNull();
        assertThat(released.events).hasSize(1);
        assertThat(released.events.getFirst().orderId()).isEqualTo(order.orderId());
        assertThat(released.events.getFirst().tenantId().value()).isEqualTo(casaId);
        assertThat(released.events.getFirst().orderNumber()).isEqualTo(order.orderNumber());
    }

    @Test
    void theLiveEndpointVerifiesWithTheLiveSecretAndReleasesALiveOrder() {
        SeededOrder order = casaOrder(10_000, PaymentEnvironment.LIVE);

        Response response = deliver(LIVE_PATH, paid("evt_Live00000000000000001", order, true), CASA_LIVE_SECRET,
                PaymentEnvironment.LIVE);

        assertThat(response.status()).isEqualTo(200);
        worker.drain();
        assertThat(orderStatus(order)).isEqualTo("NEW");
        assertThat(paymentStatus(order)).isEqualTo(PAID);
    }

    @Test
    void theRawBytesAreVerifiedNotAReserialisedCopyAndAnyContentTypeWorks() {
        SeededOrder order = casaOrder(5_000);
        // CRLF line endings and non-ASCII text: a parse-and-reserialise would not reproduce these bytes.
        String odd = new String(paid("evt_Raw000000000000000001", order), StandardCharsets.UTF_8)
                .replace("Juan Dela Cruz", "Juan Dela Cruz Pe\u00f1a \u00e9").replace("\n", "\r\n");
        byte[] body = odd.getBytes(StandardCharsets.UTF_8);
        String signature = header(body, CASA_TEST_SECRET, Instant.now(), PaymentEnvironment.TEST);

        Response form = WebhookTestSupport.post(http, port, TEST_PATH, body, signature,
                "application/x-www-form-urlencoded");
        Response plain = WebhookTestSupport.post(http, port, TEST_PATH, body, signature, "text/plain");
        Response charset = WebhookTestSupport.post(http, port, TEST_PATH, body, signature,
                "application/json; charset=utf-8");

        assertThat(form.status()).isEqualTo(200);
        assertThat(plain.status()).isEqualTo(200);
        assertThat(charset.status()).isEqualTo(200);
        assertThat(inbox()).hasSize(1);
        assertThat(only(inbox()).get("payload_sha256")).isEqualTo(WebhookTestSupport.sha256(body));
    }
    // --------------------------------------------------------------------------------------- verification

    @Test
    void anInvalidSignatureIsRefusedWithNothingStoredChangedOrLogged(CapturedOutput output) {
        SeededOrder order = casaOrder(59_000);
        byte[] body = paid("evt_Forged00000000000001", order);

        Response response = WebhookTestSupport.post(http, port, TEST_PATH, body,
                header(body, "whsk_NotTheRightSecret000000", Instant.now(), PaymentEnvironment.TEST), JSON);

        assertThat(response.status()).isEqualTo(401);
        assertThat(response.body()).doesNotContain(order.sessionId()).doesNotContain("evt_Forged")
                .doesNotContain(CASA_TEST_SECRET);
        assertNothingHappened(order);
        // No payload field reaches the log before the signature is proven.
        assertThat(output.getAll()).doesNotContain(order.sessionId()).doesNotContain("evt_Forged")
                .doesNotContain(order.orderNumber()).doesNotContain(BILLING_EMAIL).doesNotContain(CASA_TEST_SECRET);
    }

    @Test
    void aMissingOrMalformedHeaderAndAnUnreadableBodyAreRefused() {
        SeededOrder order = casaOrder(59_000);
        byte[] body = paid("evt_NoHeader0000000000001", order);

        assertThat(WebhookTestSupport.post(http, port, TEST_PATH, body, null, JSON).status()).isEqualTo(401);
        assertThat(WebhookTestSupport.post(http, port, TEST_PATH, body, "t=abc,te=zz,li=", JSON).status())
                .isEqualTo(401);
        byte[] notJson = "not json at all".getBytes(StandardCharsets.UTF_8);
        assertThat(deliver(TEST_PATH, notJson, CASA_TEST_SECRET).status()).isEqualTo(401);
        assertThat(deliver(TEST_PATH, new byte[0], CASA_TEST_SECRET).status()).isEqualTo(401);
        // Hostile nesting is refused by the parser's own limits, not by a stack overflow or a 500.
        byte[] deep = "{\"data\":".repeat(20_000).getBytes(StandardCharsets.UTF_8);
        assertThat(deliver(TEST_PATH, deep, CASA_TEST_SECRET).status()).isEqualTo(401);
        assertThat(deliver(TEST_PATH, "[1,2,3]".getBytes(StandardCharsets.UTF_8), CASA_TEST_SECRET).status())
                .isEqualTo(401);
        assertNothingHappened(order);
    }

    @Test
    void anOversizedBodyIsRefusedBeforeAnyLookup() {
        byte[] huge = new byte[300 * 1024];
        java.util.Arrays.fill(huge, (byte) ' ');
        Response response = deliver(TEST_PATH, huge, CASA_TEST_SECRET);
        assertThat(response.status()).isEqualTo(413);
    }

    @Test
    void anUnknownSessionAndAForgedSignatureAreIndistinguishable() {
        SeededOrder order = casaOrder(59_000);
        byte[] unknown = paidEvent("evt_Unknown000000000001", "cs_doesnotexist000000000001",
                order.orderNumber(), 59_000, "PHP", false);
        byte[] forged = paid("evt_Forged00000000000002", order);

        Response noSession = deliver(TEST_PATH, unknown, CASA_TEST_SECRET);
        Response badSignature = WebhookTestSupport.post(http, port, TEST_PATH, forged,
                header(forged, "whsk_WrongSecretWrongSecret00", Instant.now(), PaymentEnvironment.TEST), JSON);

        assertThat(noSession.status()).isEqualTo(401);
        assertThat(badSignature.status()).isEqualTo(401);
        assertThat(stripRequestId(noSession.body())).isEqualTo(stripRequestId(badSignature.body()));
        assertThat(inbox()).isEmpty();
    }

    @Test
    void anotherRestaurantsSecretCannotSignForThisRestaurantsSession() {
        SeededOrder casa = casaOrder(59_000);
        SeededOrder azul = azulOrder(59_000);
        // Azul's genuine secret, but Casa's session: the candidate is Casa, whose secret does not match.
        byte[] body = paid("evt_CrossTenant00000000001", casa);

        Response response = deliver(TEST_PATH, body, AZUL_TEST_SECRET);

        assertThat(response.status()).isEqualTo(401);
        assertThat(inbox()).isEmpty();
        assertNothingHappened(casa);
        assertNothingHappened(azul);
    }

    @Test
    void aTestSignatureOnTheLiveEndpointAndALiveSignatureOnTheTestEndpointAreRefused() {
        SeededOrder testOrder = casaOrder(1_000, PaymentEnvironment.TEST);
        SeededOrder liveOrder = casaOrder(1_000, PaymentEnvironment.LIVE);
        byte[] testBody = paid("evt_ModeA000000000000001", testOrder);
        byte[] liveBody = paid("evt_ModeB000000000000001", liveOrder, true);

        // Right secret and right payment, wrong endpoint: te on /live, li on /test.
        assertThat(WebhookTestSupport.post(http, port, LIVE_PATH, testBody,
                header(testBody, CASA_LIVE_SECRET, Instant.now(), PaymentEnvironment.TEST), JSON).status())
                .isEqualTo(401);
        assertThat(WebhookTestSupport.post(http, port, TEST_PATH, liveBody,
                header(liveBody, CASA_TEST_SECRET, Instant.now(), PaymentEnvironment.LIVE), JSON).status())
                .isEqualTo(401);
        // Correct signature field and secret for the endpoint, but the session belongs to the other environment.
        assertThat(WebhookTestSupport.post(http, port, LIVE_PATH, testBody,
                header(testBody, CASA_LIVE_SECRET, Instant.now(), PaymentEnvironment.LIVE), JSON).status())
                .isEqualTo(401);
        assertThat(WebhookTestSupport.post(http, port, TEST_PATH, liveBody,
                header(liveBody, CASA_TEST_SECRET, Instant.now(), PaymentEnvironment.TEST), JSON).status())
                .isEqualTo(401);
        assertThat(inbox()).isEmpty();
        assertNothingHappened(testOrder);
        assertNothingHappened(liveOrder);
    }

    @Test
    void aVerifiedEventWhoseLivemodeFlagDisagreesWithTheEndpointIsAcknowledgedAndIgnored() {
        SeededOrder order = casaOrder(59_000);
        byte[] body = paid("evt_Livemode0000000000001", order, true); // says live, delivered to /test

        Response response = deliver(TEST_PATH, body, CASA_TEST_SECRET);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).contains("ignored");
        assertThat(inbox()).isEmpty();
        worker.drain();
        assertNothingHappened(order);
    }

    @Test
    void theSignatureTimestampMustBeWithinFiveMinutes() {
        SeededOrder order = casaOrder(59_000);
        byte[] body = paid("evt_Time000000000000000001", order);

        Response old = WebhookTestSupport.post(http, port, TEST_PATH, body,
                header(body, CASA_TEST_SECRET, Instant.now().minus(Duration.ofMinutes(6)), PaymentEnvironment.TEST),
                JSON);
        Response future = WebhookTestSupport.post(http, port, TEST_PATH, body,
                header(body, CASA_TEST_SECRET, Instant.now().plus(Duration.ofMinutes(6)), PaymentEnvironment.TEST),
                JSON);
        Response fresh = WebhookTestSupport.post(http, port, TEST_PATH, body,
                header(body, CASA_TEST_SECRET, Instant.now().minus(Duration.ofMinutes(4)), PaymentEnvironment.TEST),
                JSON);

        assertThat(old.status()).isEqualTo(401);
        assertThat(future.status()).isEqualTo(401);
        assertThat(fresh.status()).isEqualTo(200);
        assertThat(inbox()).hasSize(1);
    }

    @Test
    void aCapturedRequestCannotBeReplayedWithAFreshTimestamp() {
        SeededOrder order = casaOrder(59_000);
        byte[] body = paid("evt_Replay00000000000001", order);
        String captured = header(body, CASA_TEST_SECRET, Instant.now().minus(Duration.ofMinutes(10)),
                PaymentEnvironment.TEST);
        // An attacker who only has the captured bytes cannot move the timestamp without breaking the HMAC.
        String movedTimestamp = captured.replaceFirst("t=\\d+", "t=" + Instant.now().getEpochSecond());

        assertThat(WebhookTestSupport.post(http, port, TEST_PATH, body, captured, JSON).status()).isEqualTo(401);
        assertThat(WebhookTestSupport.post(http, port, TEST_PATH, body, movedTimestamp, JSON).status())
                .isEqualTo(401);
        assertThat(inbox()).isEmpty();
    }

    // --------------------------------------------------------------------------------- types and routes

    @Test
    void aValidEventOfAnUnknownTypeIsAcknowledgedAndIgnored() {
        SeededOrder order = casaOrder(59_000);
        byte[] body = WebhookTestSupport.otherEvent("checkout_session.expired", "evt_Other000000000000001",
                order.sessionId(), false);

        Response response = deliver(TEST_PATH, body, CASA_TEST_SECRET);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).contains("ignored");
        assertThat(inbox()).isEmpty();
        assertNothingHappened(order);
    }

    @Test
    void onlyThePostRoutesForTestAndLiveArePublic() {
        for (String method : List.of("GET", "PUT", "DELETE", "PATCH")) {
            assertThat(WebhookTestSupport.send(http, port, method, TEST_PATH).status()).as(method).isEqualTo(401);
            assertThat(WebhookTestSupport.send(http, port, method, LIVE_PATH).status()).as(method).isEqualTo(401);
        }
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        for (String path : List.of("/api/webhooks/paymongo", "/api/webhooks/paymongo/", "/api/webhooks/paymongo/other",
                "/api/webhooks/paymongo/test/", "/api/webhooks/paymongo/test/extra", "/api/webhooks/other/test",
                "/api/webhooks/paymongo/TEST")) {
            assertThat(WebhookTestSupport.post(http, port, path, body, null, JSON).status()).as(path)
                    .isEqualTo(401);
        }
    }

    @Test
    void aSuccessRedirectDoesNothingAndTheCustomerSeesAnUnpaidOrderUntilTheWebhookIsProcessed() {
        SeededOrder order = casaOrder(59_000);
        // The browser comes back from the checkout page; the status read is all that can happen.
        Response afterRedirect = customerView(order);
        assertThat(afterRedirect.status()).isEqualTo(200);
        assertThat(afterRedirect.body()).contains("\"AWAITING_PAYMENT\"").doesNotContain("\"NEW\"");
        // No route lets a browser or anyone else mark an order as paid.
        for (String path : List.of("/api/public/v1/orders/" + order.publicId() + "/paid",
                "/api/public/v1/orders/" + order.publicId() + "/return",
                "/api/webhooks/paymongo/success")) {
            assertThat(WebhookTestSupport.post(http, port, path, new byte[0], null, JSON).status()).as(path)
                    .isIn(401, 403, 404, 405);
        }
        assertNothingHappened(order);

        deliver(TEST_PATH, paid("evt_Redirect0000000000001", order), CASA_TEST_SECRET);
        assertThat(customerView(order).body()).contains("\"AWAITING_PAYMENT\"");
        worker.drain();
        assertThat(customerView(order).body()).contains("\"NEW\"");
    }

    // ------------------------------------------------------------------- duplicates, replays, concurrency

    @Test
    void aDuplicateDeliveryIsAcknowledgedStoredOnceAndReleasesOnce() {
        SeededOrder order = casaOrder(59_000);
        byte[] body = paid("evt_Dup0000000000000000001", order);

        Response first = deliver(TEST_PATH, body, CASA_TEST_SECRET);
        Response second = deliver(TEST_PATH, body, CASA_TEST_SECRET);

        assertThat(first.status()).isEqualTo(200);
        assertThat(second.status()).isEqualTo(200);
        assertThat(second.body()).contains("duplicate");
        assertThat(inbox()).hasSize(1);
        worker.drain();
        assertThat(released.events).hasSize(1);
        assertThat(orderVersion(order)).isEqualTo(1L);
    }

    @Test
    void aDelayedDuplicateAfterTheOrderWasReleasedAndMovedOnChangesNothing() {
        SeededOrder order = casaOrder(59_000);
        byte[] body = paid("evt_Late0000000000000000001", order);
        deliver(TEST_PATH, body, CASA_TEST_SECRET);
        worker.drain();
        // The kitchen has moved the order on since.
        jdbc.update("update orders set status = 'PREPARING', version = version + 1 where id = ?", order.orderId());

        Response late = deliver(TEST_PATH, body, CASA_TEST_SECRET);
        worker.drain();

        assertThat(late.status()).isEqualTo(200);
        assertThat(orderStatus(order)).isEqualTo("PREPARING");
        assertThat(released.events).hasSize(1);
        assertThat(inbox()).hasSize(1);
    }

    @Test
    void aSecondEventForTheSameSessionIsHarmlessAndTheOrderIsReleasedOnce() {
        SeededOrder order = casaOrder(59_000);
        deliver(TEST_PATH, paid("evt_First00000000000000001", order), CASA_TEST_SECRET);
        deliver(TEST_PATH, paid("evt_Second0000000000000001", order), CASA_TEST_SECRET);
        assertThat(inbox()).hasSize(2);

        assertThat(worker.drain()).isEqualTo(2);

        assertThat(released.events).hasSize(1);
        assertThat(orderVersion(order)).isEqualTo(1L);
        assertThat(jdbc.queryForList("select result_code from payment_webhook_events order by received_at, id",
                String.class)).containsExactlyInAnyOrder("RELEASED", "ALREADY_PAID");
        assertThat(jdbc.queryForObject("select count(*) from order_status_events where order_id = ?", Integer.class,
                order.orderId())).isEqualTo(2);
    }

    @Test
    void anEventThatArrivesAfterTheOrderMovedOnIsRecordedAndChangesNothing() {
        SeededOrder order = casaOrder(59_000);
        deliver(TEST_PATH, paid("evt_First00000000000000002", order), CASA_TEST_SECRET);
        worker.drain();
        jdbc.update("update orders set status = 'READY', version = version + 1 where id = ?", order.orderId());
        deliver(TEST_PATH, paid("evt_OutOfOrder00000000001", order), CASA_TEST_SECRET);

        worker.drain();

        assertThat(orderStatus(order)).isEqualTo("READY");
        assertThat(released.events).hasSize(1);
    }

    @Test
    void concurrentDeliveriesOfOneEventStoreOneRowAndReleaseOnce() throws Exception {
        SeededOrder order = casaOrder(59_000);
        byte[] body = paid("evt_Race00000000000000001", order);
        String signature = header(body, CASA_TEST_SECRET, Instant.now(), PaymentEnvironment.TEST);

        List<Response> responses = concurrently(10,
                () -> WebhookTestSupport.post(http, port, TEST_PATH, body, signature, JSON));

        assertThat(responses).extracting(Response::status).containsOnly(200);
        assertThat(responses).filteredOn(response -> response.body().contains("accepted")).hasSize(1);
        assertThat(inbox()).hasSize(1);
        worker.drain();
        assertThat(released.events).hasSize(1);
    }

    @Test
    void concurrentWorkersClaimEachRowOnceAndReleaseEachOrderOnce() throws Exception {
        List<SeededOrder> orders = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            SeededOrder order = casaOrder(10_000 + i);
            orders.add(order);
            // Two different events per order, as PayMongo may send, so workers contend on the same payment.
            deliver(TEST_PATH, paid("evt_A%023d".formatted(i), order), CASA_TEST_SECRET);
            deliver(TEST_PATH, paid("evt_B%023d".formatted(i), order), CASA_TEST_SECRET);
        }
        assertThat(inbox()).hasSize(24);

        AtomicInteger processed = new AtomicInteger();
        concurrently(6, () -> {
            processed.addAndGet(worker.drain());
            return null;
        });

        assertThat(processed.get()).isEqualTo(24);
        assertThat(released.events).hasSize(12);
        assertThat(released.events).extracting(event -> event.orderId().toString())
                .containsExactlyInAnyOrderElementsOf(orders.stream().map(order -> order.orderId().toString()).toList());
        for (SeededOrder order : orders) {
            assertThat(orderStatus(order)).isEqualTo("NEW");
            assertThat(orderVersion(order)).isEqualTo(1L);
            assertThat(paymentStatus(order)).isEqualTo(PAID);
            assertThat(jdbc.queryForObject("select count(*) from order_status_events where order_id = ?",
                    Integer.class, order.orderId())).isEqualTo(2);
        }
        // Every row was processed by exactly one worker, once.
        assertThat(jdbc.queryForList("select distinct attempt_count from payment_webhook_events", Integer.class))
                .containsExactly(1);
        assertThat(jdbc.queryForList("select result_code from payment_webhook_events", String.class))
                .filteredOn("RELEASED"::equals).hasSize(12);
        assertThat(jdbc.queryForList("select result_code from payment_webhook_events", String.class))
                .filteredOn("ALREADY_PAID"::equals).hasSize(12);
    }

    // ------------------------------------------------------------------------------- tenant isolation

    @Test
    void eachRestaurantsEventsOnlyTouchItsOwnOrderEvenWithTheSameEventIdAndReference() {
        SeededOrder casa = casaOrder(30_000);
        SeededOrder azul = azulOrder(30_000);
        // Both restaurants number their first order of the day the same, so the reference alone cannot identify one.
        assertThat(azul.orderNumber()).isEqualTo(casa.orderNumber());
        String sharedEventId = "evt_Shared000000000000001";

        assertThat(deliver(TEST_PATH, paid(sharedEventId, casa), CASA_TEST_SECRET).status()).isEqualTo(200);
        assertThat(deliver(TEST_PATH, paid(sharedEventId, azul), AZUL_TEST_SECRET).status()).isEqualTo(200);
        assertThat(inbox()).hasSize(2);

        worker.drain();

        assertThat(orderStatus(casa)).isEqualTo("NEW");
        assertThat(orderStatus(azul)).isEqualTo("NEW");
        assertThat(released.events).extracting(event -> event.tenantId().value())
                .containsExactlyInAnyOrder(casaId, azulId);
    }

    // ----------------------------------------------------------------------------- mismatches and failures

    @Test
    void anAmountThatDiffersFromThePaymentIsRetainedAsFailedAndNeverReleases() {
        SeededOrder order = casaOrder(59_000);
        deliver(TEST_PATH, paidEvent("evt_Amount000000000000001", order.sessionId(), order.orderNumber(), 100, "PHP",
                false), CASA_TEST_SECRET);

        worker.drain();

        assertFailedAndUnreleased(order, "AMOUNT_MISMATCH");
    }

    @Test
    void aCurrencyOtherThanPhpIsRetainedAsFailedAndNeverReleases() {
        SeededOrder order = casaOrder(59_000);
        deliver(TEST_PATH, paidEvent("evt_Currency0000000000001", order.sessionId(), order.orderNumber(), 59_000,
                "USD", false), CASA_TEST_SECRET);

        worker.drain();

        assertFailedAndUnreleased(order, "CURRENCY_MISMATCH");
    }

    @Test
    void aReferenceThatIsNotTheOrdersNumberIsRetainedAsFailedAndNeverReleases() {
        SeededOrder order = casaOrder(59_000);
        deliver(TEST_PATH, paidEvent("evt_Reference000000000001", order.sessionId(), "20260101-9999", 59_000, "PHP",
                false), CASA_TEST_SECRET);

        worker.drain();

        assertFailedAndUnreleased(order, "REFERENCE_MISMATCH");
    }

    @Test
    void aPaidEventWithoutAUsableAmountIsRetainedAsFailedAndNeverReleases() {
        SeededOrder order = casaOrder(59_000);
        for (Object amount : List.of("\"59000\"", "590.5", "-1", "0", "null")) {
            deliver(TEST_PATH, paidEvent("evt_Bad%020d".formatted(amount.hashCode() & 0xffff), order.sessionId(),
                    order.orderNumber(), amount, "PHP", false), CASA_TEST_SECRET);
        }
        assertThat(inbox()).hasSize(5);

        worker.drain();

        assertThat(jdbc.queryForList("select distinct result_code from payment_webhook_events", String.class))
                .containsExactly("MALFORMED_EVENT");
        assertThat(jdbc.queryForList("select distinct status from payment_webhook_events", String.class))
                .containsExactly("FAILED");
        assertThat(orderStatus(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(paymentStatus(order)).isEqualTo("PENDING");
        assertThat(released.events).isEmpty();
    }

    @Test
    void aPaidEventForAClosedPaymentIsRetainedForAnOperatorAndNeverReleasesTheOrder() {
        for (String closed : List.of("FAILED", "EXPIRED")) {
            SeededOrder order = casaOrder(59_000, PaymentEnvironment.TEST, closed);
            deliver(TEST_PATH, paid("evt_Closed" + closed + "000000001", order), CASA_TEST_SECRET);
        }

        worker.drain();

        assertThat(jdbc.queryForList("select result_code from payment_webhook_events", String.class))
                .containsOnly("PAYMENT_NOT_PENDING");
        assertThat(jdbc.queryForList("select status from payment_webhook_events", String.class))
                .containsOnly("FAILED");
        assertThat(jdbc.queryForObject("select count(*) from orders where status <> 'AWAITING_PAYMENT'",
                Integer.class)).isZero();
        assertThat(released.events).isEmpty();
    }

    @Test
    void aPaidEventForAnOrderThatIsNoLongerAwaitingPaymentLeavesBothRowsAlone() {
        SeededOrder order = casaOrder(59_000);
        jdbc.update("update orders set status = 'PAYMENT_FAILED' where id = ?", order.orderId());
        deliver(TEST_PATH, paid("evt_NotAwaiting00000000001", order), CASA_TEST_SECRET);

        worker.drain();

        assertThat(only(inbox()).get("result_code")).isEqualTo("ORDER_NOT_AWAITING_PAYMENT");
        assertThat(only(inbox()).get("status")).isEqualTo("FAILED");
        assertThat(orderStatus(order)).isEqualTo("PAYMENT_FAILED");
        assertThat(paymentStatus(order)).isEqualTo("PENDING");
        assertThat(released.events).isEmpty();
    }

    // ------------------------------------------------------------------------------ retry and atomicity

    @Test
    void anUnexpectedFailureKeepsTheRowForARetryWithBoundedBackoffThenGivesUp() {
        SeededOrder order = casaOrder(59_000);
        deliver(TEST_PATH, paid("evt_Retry0000000000000001", order), CASA_TEST_SECRET);
        Mockito.doThrow(new IllegalStateException("database exploded with value 59000"))
                .when(settlement).settle(Mockito.any());

        assertThat(worker.drain()).isEqualTo(1);

        Map<String, Object> afterFirst = only(inbox());
        assertThat(afterFirst.get("status")).isEqualTo("PENDING");
        assertThat(((Number) afterFirst.get("attempt_count")).intValue()).isEqualTo(1);
        assertThat(afterFirst.get("result_code")).isEqualTo("INTERNAL_ERROR");
        Instant next = nextAttempt();
        assertThat(next).isAfter(Instant.now().plusSeconds(20)).isBefore(Instant.now().plusSeconds(60));
        assertThat(orderStatus(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(paymentStatus(order)).isEqualTo("PENDING");
        // Not due yet: the worker leaves it alone.
        assertThat(worker.drain()).isZero();

        makeDue();
        assertThat(worker.drain()).isEqualTo(1);
        Instant second = nextAttempt();
        assertThat(second).isAfter(Instant.now().plusSeconds(50)).isBefore(Instant.now().plusSeconds(100));

        makeDue();
        worker.drain();
        Map<String, Object> exhausted = only(inbox());
        assertThat(exhausted.get("status")).isEqualTo("FAILED");
        assertThat(exhausted.get("result_code")).isEqualTo("RETRIES_EXHAUSTED");
        assertThat(((Number) exhausted.get("attempt_count")).intValue()).isEqualTo(3);
        assertThat(orderStatus(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(released.events).isEmpty();
    }

    @Test
    void aRetryAfterATransientFailureReleasesExactlyOnce() {
        SeededOrder order = casaOrder(59_000);
        deliver(TEST_PATH, paid("evt_Recover00000000000001", order), CASA_TEST_SECRET);
        Mockito.doThrow(new IllegalStateException("transient")).doCallRealMethod()
                .when(settlement).settle(Mockito.any());

        worker.drain();
        assertThat(orderStatus(order)).isEqualTo("AWAITING_PAYMENT");
        makeDue();
        worker.drain();

        assertThat(orderStatus(order)).isEqualTo("NEW");
        assertThat(released.events).hasSize(1);
        assertThat(((Number) only(inbox()).get("attempt_count")).intValue()).isEqualTo(2);
        assertThat(only(inbox()).get("result_code")).isEqualTo("RELEASED");
    }

    @Test
    void theReleaseIsOneTransactionSoAFailureAfterTheChangesLeavesNoPartialState() {
        SeededOrder order = casaOrder(59_000);
        deliver(TEST_PATH, paid("evt_Atomic0000000000000001", order), CASA_TEST_SECRET);
        // The domain event is raised after the payment and the order were changed, inside the same transaction.
        released.failNext = true;

        worker.drain();

        assertThat(paymentStatus(order)).isEqualTo("PENDING");
        assertThat(orderStatus(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(orderVersion(order)).isZero();
        assertThat(jdbc.queryForList("select status from order_status_events where order_id = ?", String.class,
                order.orderId())).containsExactly("AWAITING_PAYMENT");
        assertThat(only(inbox()).get("status")).isEqualTo("PENDING");
        assertThat(released.events).isEmpty();

        makeDue();
        worker.drain();

        assertThat(paymentStatus(order)).isEqualTo(PAID);
        assertThat(orderStatus(order)).isEqualTo("NEW");
        assertThat(released.events).hasSize(1);
    }

    // ------------------------------------------------------------------ abandonment and reconciliation

    @Test
    void stalePendingAndAbandonedPaymentsAreNotedNotPaidAndStayOutOfTheKitchen() {
        SeededOrder fresh = casaOrder(1_000);
        SeededOrder stale = casaOrder(2_000);
        SeededOrder abandoned = casaOrder(3_000);
        SeededOrder reserved = casaOrder(4_000);
        SeededOrder failed = casaOrder(5_000, PaymentEnvironment.TEST, "FAILED");
        SeededOrder expired = casaOrder(6_000, PaymentEnvironment.TEST, "EXPIRED");
        age(stale, "25 hours");
        becomeCreating(abandoned, "2 hours", false);
        becomeCreating(reserved, "2 hours", true);
        age(failed, "72 hours");
        age(expired, "72 hours");

        PaymentReconciliationJob.Summary first = reconciliation.reconcile(Instant.now());
        PaymentReconciliationJob.Summary second = reconciliation.reconcile(Instant.now());

        assertThat(first.staleNoted()).isEqualTo(1);
        assertThat(first.abandonedNoted()).isEqualTo(1);
        assertThat(first.failedEvents()).isZero();
        assertThat(second.staleNoted()).isZero();
        assertThat(second.abandonedNoted()).isZero();
        assertThat(note(stale)).isEqualTo("STALE_UNPAID");
        assertThat(note(abandoned)).isEqualTo("ABANDONED_CREATING");
        assertThat(note(fresh)).isNull();
        assertThat(note(reserved)).isNull();
        assertThat(note(failed)).isNull();
        assertThat(note(expired)).isNull();
        // Notes only: no status moved, nothing is paid, no order reached the kitchen.
        assertThat(paymentStatus(stale)).isEqualTo("PENDING");
        assertThat(paymentStatus(abandoned)).isEqualTo("CREATING");
        assertThat(paymentStatus(failed)).isEqualTo("FAILED");
        assertThat(paymentStatus(expired)).isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("select count(*) from payments where status = 'PAID'", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from orders where status <> 'AWAITING_PAYMENT'",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from order_status_events where status = 'NEW'",
                Integer.class)).isZero();
        assertThat(released.events).isEmpty();
    }

    @Test
    void aLatePaymentOnAStalePendingSessionStillReleasesTheOrderAndClearsTheNote() {
        SeededOrder order = casaOrder(59_000);
        age(order, "30 hours");
        reconciliation.reconcile(Instant.now());
        assertThat(note(order)).isEqualTo("STALE_UNPAID");

        deliver(TEST_PATH, paid("evt_Late0000000000000000002", order), CASA_TEST_SECRET);
        worker.drain();

        assertThat(orderStatus(order)).isEqualTo("NEW");
        assertThat(paymentStatus(order)).isEqualTo(PAID);
        assertThat(note(order)).isNull();
        assertThat(released.events).hasSize(1);
    }

    @Test
    void eachReconciliationPassIsBoundedByItsBatchSize() {
        for (int i = 0; i < 5; i++) {
            age(casaOrder(1_000 + i), "25 hours");
        }
        PaymentReconciliationJob bounded = new PaymentReconciliationJob(jdbcClient, inboxStore,
                new PaymentWebhookProperties(new PaymentWebhookProperties.Worker(20, 8, Duration.ofSeconds(5),
                        Duration.ofMinutes(5)),
                        new PaymentWebhookProperties.Reconciliation(2, Duration.ofHours(1), Duration.ofHours(24))),
                clock);

        assertThat(bounded.reconcile(Instant.now()).staleNoted()).isEqualTo(2);
        assertThat(bounded.reconcile(Instant.now()).staleNoted()).isEqualTo(2);
        assertThat(bounded.reconcile(Instant.now()).staleNoted()).isEqualTo(1);
        assertThat(bounded.reconcile(Instant.now()).staleNoted()).isZero();
    }

    @Test
    void reconciliationReportsEventsKeptForAnOperatorWithoutChangingThem() {
        SeededOrder order = casaOrder(59_000);
        deliver(TEST_PATH, paidEvent("evt_Keep00000000000000001", order.sessionId(), order.orderNumber(), 1, "PHP",
                false), CASA_TEST_SECRET);
        worker.drain();
        Map<String, Object> before = only(inbox());
        List<Object> columns = List.of(before.get("status"), before.get("result_code"), before.get("attempt_count"),
                before.get("finished_at"), before.get("next_attempt_at"));

        PaymentReconciliationJob.Summary summary = reconciliation.reconcile(Instant.now());

        assertThat(summary.failedEvents()).isEqualTo(1);
        Map<String, Object> after = only(inbox());
        assertThat(List.of(after.get("status"), after.get("result_code"), after.get("attempt_count"),
                after.get("finished_at"), after.get("next_attempt_at"))).isEqualTo(columns);
        assertThat(paymentStatus(order)).isEqualTo("PENDING");
    }
    // ------------------------------------------------------------------------------ logs and stored data

    @Test
    void noPayloadSecretOrCustomerDetailIsLoggedOrStored(CapturedOutput output) {
        SeededOrder order = casaOrder(59_000);
        byte[] body = paid("evt_Quiet0000000000000001", order);
        deliver(TEST_PATH, body, CASA_TEST_SECRET);
        worker.drain();
        deliver(TEST_PATH, body, CASA_TEST_SECRET);

        assertThat(output.getAll()).doesNotContain(BILLING_EMAIL).doesNotContain("Juan Dela Cruz")
                .doesNotContain("+639171234567").doesNotContain(CASA_TEST_SECRET).doesNotContain(CASA_TEST_KEY)
                .doesNotContain(order.token());
        assertThat(jdbc.queryForList("select cast(row_to_json(e) as text) from payment_webhook_events e",
                String.class)).noneMatch(json -> json.contains(BILLING_EMAIL) || json.contains("Juan")
                        || json.contains("+639171234567") || json.contains(CASA_TEST_SECRET));
    }

    // -------------------------------------------------------------------------------- database guarantees

    @Test
    void theDatabaseRefusesDuplicateEventsCrossTenantPaymentsAndInconsistentRows() {
        SeededOrder casa = casaOrder(1_000);
        SeededOrder azul = azulOrder(1_000);
        deliver(TEST_PATH, paid("evt_Db00000000000000000001", casa), CASA_TEST_SECRET);
        Map<String, Object> row = only(inbox());
        UUID paymentId = (UUID) row.get("payment_id");
        UUID azulPayment = jdbc.queryForObject("select id from payments where order_id = ?", UUID.class,
                azul.orderId());

        // Unique per restaurant and provider event id.
        assertThatThrownBy(() -> insertInbox(casaId, paymentId, "evt_Db00000000000000000001", "PENDING"))
                .isInstanceOf(DataAccessException.class);
        // A payment of another restaurant cannot be named by this restaurant's row.
        assertThatThrownBy(() -> insertInbox(casaId, azulPayment, "evt_Db00000000000000000002", "PENDING"))
                .isInstanceOf(DataAccessException.class);
        // Status and its finish time agree; unknown statuses are refused.
        assertThatThrownBy(() -> insertInbox(casaId, paymentId, "evt_Db00000000000000000003", "PROCESSED"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertInbox(casaId, paymentId, "evt_Db00000000000000000004", "DONE"))
                .isInstanceOf(DataAccessException.class);
        // History is never deleted by a cascade.
        assertThatThrownBy(() -> jdbc.update("delete from payments where id = ?", paymentId))
                .isInstanceOf(DataAccessException.class);
        // A PAID payment must say when.
        assertThatThrownBy(() -> jdbc.update("update payments set status = 'PAID' where id = ?", paymentId))
                .isInstanceOf(DataAccessException.class);
        // The same event id in another restaurant is a different event.
        insertInbox(azulId, azulPayment, "evt_Db00000000000000000001", "PENDING");
    }

    // ------------------------------------------------------------------------------------------ helpers

    private SeededOrder casaOrder(long total) {
        return casaOrder(total, PaymentEnvironment.TEST);
    }

    private SeededOrder casaOrder(long total, PaymentEnvironment environment) {
        return casaOrder(total, environment, "PENDING");
    }

    private SeededOrder casaOrder(long total, PaymentEnvironment environment, String paymentStatus) {
        return WebhookTestSupport.order(jdbc, casaId, casaTable, ++sequence, total, environment, paymentStatus);
    }

    private SeededOrder azulOrder(long total) {
        return WebhookTestSupport.order(jdbc, azulId, azulTable, 1, total, PaymentEnvironment.TEST, "PENDING");
    }

    private byte[] paid(String eventId, SeededOrder order) {
        return paid(eventId, order, false);
    }

    private byte[] paid(String eventId, SeededOrder order, boolean livemode) {
        return paidEvent(eventId, order.sessionId(), order.orderNumber(), order.total(), "PHP", livemode);
    }

    private Response deliver(String path, byte[] body, String secret) {
        return deliver(path, body, secret, PaymentEnvironment.TEST);
    }

    private Response deliver(String path, byte[] body, String secret, PaymentEnvironment mode) {
        return WebhookTestSupport.post(http, port, path, body, header(body, secret, Instant.now(), mode), JSON);
    }

    private Response customerView(SeededOrder order) {
        try {
            var request = java.net.http.HttpRequest.newBuilder(
                    java.net.URI.create("http://localhost:" + port + "/api/public/v1/orders/" + order.publicId()))
                    .header("X-Order-Token", order.token()).GET().build();
            var response = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body(), response.headers());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Map<String, Object>> inbox() {
        return jdbc.queryForList("select * from payment_webhook_events order by received_at, id");
    }

    private String orderStatus(SeededOrder o) {
        return jdbc.queryForObject("select status from orders where id = ?", String.class, o.orderId());
    }

    private long orderVersion(SeededOrder o) {
        return jdbc.queryForObject("select version from orders where id = ?", Long.class, o.orderId());
    }

    private String paymentStatus(SeededOrder o) {
        return jdbc.queryForObject("select status from payments where order_id = ?", String.class, o.orderId());
    }

    private String note(SeededOrder o) {
        return jdbc.queryForObject("select reconciliation_code from payments where order_id = ?", String.class,
                o.orderId());
    }

    /** Makes the order's payment look as if it was last touched {@code interval} ago. */
    private void age(SeededOrder o, String interval) {
        jdbc.update("update payments set updated_at = now() - ?::interval where order_id = ?", interval, o.orderId());
    }

    /** A payment whose provider call never produced a session, idle for {@code interval}. */
    private void becomeCreating(SeededOrder o, String interval, boolean leaseStillHeld) {
        jdbc.update("update payments set status = 'CREATING', provider_session_id = null, checkout_url = null, "
                + "updated_at = now() - ?::interval, lease_expires_at = " + (leaseStillHeld
                        ? "now() + interval '1 hour'" : "null") + " where order_id = ?", interval, o.orderId());
    }
    private Instant nextAttempt() {
        return jdbc.queryForObject("select next_attempt_at from payment_webhook_events", java.sql.Timestamp.class)
                .toInstant();
    }

    private void makeDue() {
        jdbc.update("update payment_webhook_events set next_attempt_at = now() - interval '1 second' "
                + "where status = 'PENDING'");
    }

    /** Nothing was stored, released, recorded or published for this order. */
    private void assertNothingHappened(SeededOrder order) {
        assertThat(orderStatus(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(orderVersion(order)).isZero();
        assertThat(paymentStatus(order)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("select count(*) from order_status_events where order_id = ?", Integer.class,
                order.orderId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from payment_webhook_events", Integer.class)).isZero();
        assertThat(released.events).isEmpty();
    }

    private void assertFailedAndUnreleased(SeededOrder order, String code) {
        Map<String, Object> row = only(inbox());
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("result_code")).isEqualTo(code);
        assertThat(orderStatus(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(paymentStatus(order)).isEqualTo("PENDING");
        assertThat(orderVersion(order)).isZero();
        assertThat(released.events).isEmpty();
        // Retained, not retried: the same worker pass does not pick a failed row up again.
        assertThat(worker.drain()).isZero();
    }

    private void insertInbox(UUID restaurantId, UUID paymentId, String eventId, String status) {
        jdbc.update("insert into payment_webhook_events (id, restaurant_id, payment_id, environment, "
                + "provider_event_id, event_type, provider_session_id, payload_sha256, status, next_attempt_at, "
                + "received_at) values (?, ?, ?, 'TEST', ?, 'checkout_session.payment.paid', 'cs_x12345678', ?, ?, "
                + "now(), now())", UUID.randomUUID(), restaurantId, paymentId, eventId, new byte[32], status);
    }

    private static String stripRequestId(String problem) {
        return problem.replaceAll("\"requestId\"\\s*:\\s*\"[^\"]*\"", "").replaceAll("\"instance\"\\s*:\\s*\"[^\"]*\"", "");
    }

    private <T> List<T> concurrently(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.call();
                }));
            }
            ready.await(10, TimeUnit.SECONDS);
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
