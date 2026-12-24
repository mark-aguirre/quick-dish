package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static ph.quickdish.api.payment.WebhookTestSupport.header;
import static ph.quickdish.api.payment.WebhookTestSupport.only;
import static ph.quickdish.api.payment.WebhookTestSupport.paidEvent;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.ordering.OrderPaymentRelease;
import ph.quickdish.api.payment.WebhookTestSupport.ReleaseRecorder;
import ph.quickdish.api.payment.WebhookTestSupport.Response;
import ph.quickdish.api.payment.WebhookTestSupport.SeededOrder;
import ph.quickdish.api.promotion.PromotionReservationService;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;
import ph.quickdish.api.tenant.StorePaymentCredentialsCommand;

/**
 * A deployment takes payments in exactly one environment ({@code quickdish.payment.environment}). Whatever that is, a
 * webhook for the other environment must never release an order: not when it arrives (ingress), and not when a row
 * stored earlier is settled (a row received before the deployment switched between TEST and LIVE).
 *
 * <p>The tests are written once, in terms of the active and the other environment, and run twice: with TEST active
 * ({@link ActiveTestEnvironmentWebhookIT}) and with LIVE active ({@link ActiveLiveEnvironmentWebhookIT}). A switch is
 * simulated by settling with a worker whose settlement was configured with the other environment.
 */
abstract class AbstractActiveEnvironmentWebhookIT {

    private static final String JSON = "application/json";
    private static final Map<PaymentEnvironment, String> SECRETS = Map.of(
            PaymentEnvironment.TEST, "whsk_CasaTestWebhookSecret000001",
            PaymentEnvironment.LIVE, "whsk_CasaLiveWebhookSecret000001");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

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
    private PaymentProperties properties;
    @Autowired
    private PaymentWebhookProperties webhookProperties;
    @Autowired
    private PaymentRepository payments;
    @Autowired
    private OrderPaymentRelease orderRelease;

    @org.springframework.beans.factory.annotation.Autowired
    private ph.quickdish.api.tab.TabPaymentRelease tabRelease;
    @Autowired
    private PromotionReservationService reservations;
    @Autowired
    private SettlementLedger ledger;
    @Autowired
    private WebhookInboxStore inboxStore;
    @Autowired
    private RefundSettlement refundSettlement;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private Clock clock;
    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private UUID restaurantId;
    private UUID tableId;
    private int sequence;

    /** The environment the deployment under test is configured for. */
    abstract PaymentEnvironment active();

    private PaymentEnvironment other() {
        return active() == PaymentEnvironment.TEST ? PaymentEnvironment.LIVE : PaymentEnvironment.TEST;
    }

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        released.events.clear();
        sequence = 0;
        restaurantId = WebhookTestSupport.restaurant(jdbc, "casa-verde", "Casa Verde");
        tableId = WebhookTestSupport.table(jdbc, scenes, restaurantId, "Table 7");
        credentials.store(new StorePaymentCredentialsCommand(restaurantId, "TEST", "sk_test_CasaTestSecretKey0000001",
                "hook_casatest1", SECRETS.get(PaymentEnvironment.TEST), List.of("card", "gcash")));
        credentials.store(new StorePaymentCredentialsCommand(restaurantId, "LIVE", "sk_live_CasaLiveSecretKey000001",
                "hook_casalive1", SECRETS.get(PaymentEnvironment.LIVE), List.of("card", "gcash")));
    }

    @Test
    void theConfiguredEnvironmentIsTheOneUnderTest() {
        assertThat(properties.environment()).isEqualTo(active());
    }

    // ------------------------------------------------------------------------------------------ ingress

    @Test
    void anEventForTheActiveEnvironmentIsStoredAndReleasesTheOrder() {
        SeededOrder order = order(active());

        Response response = deliver(active(), paid("evt_Active000000000000001", order, active()));

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).contains("accepted");
        assertThat(worker.drain()).isEqualTo(1);
        assertThat(orderStatus(order)).isEqualTo("NEW");
        assertThat(paymentStatus(order)).isEqualTo("PAID");
        assertThat(released.events).hasSize(1);
        assertThat(only(inbox()).get("result_code")).isEqualTo("RELEASED");
    }

    @Test
    void aVerifiedEventForTheOtherEnvironmentIsIgnoredAndLeavesNoState() {
        SeededOrder order = order(other());
        byte[] body = paid("evt_Other0000000000000001", order, other());

        // Genuinely signed with the restaurant's secret for the other environment, on that environment's endpoint.
        Response first = deliver(other(), body);
        Response again = deliver(other(), body);

        for (Response response : List.of(first, again)) {
            assertThat(response.status()).isEqualTo(200);
            // Exactly the generic acknowledgement: no environment, tenant, session or order in it.
            assertThat(response.body()).isEqualTo("{\"status\":\"ignored\"}");
        }
        assertThat(inbox()).isEmpty();
        assertThat(worker.drain()).isZero();
        assertUntouched(order);
    }

    @Test
    void anUnverifiableEventForTheOtherEnvironmentIsStillRefusedNotIgnored() {
        SeededOrder order = order(other());
        byte[] body = paid("evt_OtherForged0000000001", order, other());

        // The environment is not revealed to someone who cannot sign: forged and unknown requests get the 401.
        Response forged = WebhookTestSupport.post(http, port, path(other()), body,
                header(body, "whsk_NotTheRightSecret000000", Instant.now(), other()), JSON);

        assertThat(forged.status()).isEqualTo(401);
        assertThat(inbox()).isEmpty();
        assertUntouched(order);
    }

    // ----------------------------------------------------------------------------------- settlement

    @Test
    void aRowStoredBeforeTheDeploymentSwitchedAwayFromItsEnvironmentFailsAndReleasesNothing() {
        SeededOrder order = order(active());
        byte[] body = paid("evt_BeforeSwitch0000000001", order, active());
        // Received while this environment was active: stored and acknowledged.
        assertThat(deliver(active(), body).body()).contains("accepted");
        assertThat(only(inbox()).get("status")).isEqualTo("PENDING");

        // The deployment is then switched to the other environment before the worker gets to the row.
        assertThat(workerForDeploymentIn(other()).drain()).isEqualTo(1);

        Map<String, Object> row = only(inbox());
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("result_code")).isEqualTo("ENVIRONMENT_NOT_ACTIVE");
        assertUntouchedExceptInbox(order);
        // Kept for an operator, not retried by any worker.
        assertThat(workerForDeploymentIn(other()).drain()).isZero();
        assertThat(worker.drain()).isZero();
        assertUntouchedExceptInbox(order);
    }

    @Test
    void aStoredRowForAPaymentOfTheOtherEnvironmentFailsAndReleasesNothing() {
        SeededOrder order = order(other());
        // Stored when the other environment was active, as ingress would have done then.
        storeAsIngress(order, "evt_PreExisting000000001", other());

        assertThat(worker.drain()).isEqualTo(1);

        Map<String, Object> row = only(inbox());
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("result_code")).isEqualTo("ENVIRONMENT_NOT_ACTIVE");
        assertUntouchedExceptInbox(order);
        assertThat(worker.drain()).isZero();
    }

    @Test
    void aStoredRowWhoseOwnEnvironmentIsNotActiveFailsEvenIfThePaymentIsActive() {
        SeededOrder order = order(active());
        storeAsIngress(order, "evt_RowEnvironment0000001", other());

        assertThat(worker.drain()).isEqualTo(1);

        assertThat(only(inbox()).get("result_code")).isEqualTo("ENVIRONMENT_NOT_ACTIVE");
        assertUntouchedExceptInbox(order);
    }

    @Test
    void anAlreadyPaidPaymentOfTheOtherEnvironmentIsNotTouchedEither() {
        SeededOrder order = order(other());
        jdbc.update("update payments set status = 'PAID', paid_at = now() where order_id = ?", order.orderId());
        storeAsIngress(order, "evt_PaidOther0000000000001", other());

        assertThat(worker.drain()).isEqualTo(1);

        assertThat(only(inbox()).get("result_code")).isEqualTo("ENVIRONMENT_NOT_ACTIVE");
        assertThat(orderStatus(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(released.events).isEmpty();
    }

    // -------------------------------------------------------------------------------------- helpers

    private SeededOrder order(PaymentEnvironment environment) {
        return WebhookTestSupport.order(jdbc, restaurantId, tableId, ++sequence, 59_000, environment, "PENDING");
    }

    private static String path(PaymentEnvironment environment) {
        return "/api/webhooks/paymongo/" + (environment == PaymentEnvironment.TEST ? "test" : "live");
    }

    private static byte[] paid(String eventId, SeededOrder order, PaymentEnvironment environment) {
        return paidEvent(eventId, order.sessionId(), order.orderNumber(), order.total(), "PHP",
                environment == PaymentEnvironment.LIVE);
    }

    /** Signs with the restaurant's secret for {@code environment} and posts to that environment's endpoint. */
    private Response deliver(PaymentEnvironment environment, byte[] body) {
        return WebhookTestSupport.post(http, port, path(environment), body,
                header(body, SECRETS.get(environment), Instant.now(), environment), JSON);
    }

    /** What ingress would have stored if the deployment had been in {@code environment} when the event arrived. */
    private void storeAsIngress(SeededOrder order, String eventId, PaymentEnvironment environment) {
        byte[] body = paid(eventId, order, environment);
        PayMongoEvent event = PayMongoEvent.from(PayMongoEvent.parse(body).orElseThrow());
        UUID paymentId = jdbc.queryForObject("select id from payments where order_id = ?", UUID.class,
                order.orderId());
        assertThat(inboxStore.insertIfNew(restaurantId, paymentId, environment, event,
                WebhookTestSupport.sha256(body), clock.instant())).isTrue();
    }

    /** The same worker and store, but a settlement configured as if the deployment were in {@code environment}. */
    private PaymentWebhookWorker workerForDeploymentIn(PaymentEnvironment environment) {
        PaymentProperties switched = new PaymentProperties(environment, properties.paymongo(),
                properties.reservation(), properties.fake());
        return new PaymentWebhookWorker(inboxStore,
                new PaymentSettlement(payments, orderRelease, tabRelease, reservations, ledger, switched, clock),
                refundSettlement,
                transactions, webhookProperties, clock);
    }

    private List<Map<String, Object>> inbox() {
        return jdbc.queryForList("select * from payment_webhook_events order by received_at, id");
    }

    private String orderStatus(SeededOrder order) {
        return jdbc.queryForObject("select status from orders where id = ?", String.class, order.orderId());
    }

    private String paymentStatus(SeededOrder order) {
        return jdbc.queryForObject("select status from payments where order_id = ?", String.class, order.orderId());
    }

    /** Nothing stored, released or recorded: payment PENDING, order AWAITING_PAYMENT, one timeline row, no event. */
    private void assertUntouched(SeededOrder order) {
        assertThat(jdbc.queryForObject("select count(*) from payment_webhook_events", Integer.class)).isZero();
        assertUntouchedExceptInbox(order);
    }

    private void assertUntouchedExceptInbox(SeededOrder order) {
        assertThat(paymentStatus(order)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("select paid_at from payments where order_id = ?", java.sql.Timestamp.class,
                order.orderId())).isNull();
        assertThat(orderStatus(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(jdbc.queryForObject("select version from orders where id = ?", Long.class, order.orderId()))
                .isZero();
        assertThat(jdbc.queryForList("select status from order_status_events where order_id = ? order by sequence",
                String.class, order.orderId())).containsExactly("AWAITING_PAYMENT");
        assertThat(released.events).isEmpty();
    }
}
