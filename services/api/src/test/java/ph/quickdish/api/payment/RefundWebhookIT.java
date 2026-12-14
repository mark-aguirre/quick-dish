package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static ph.quickdish.api.payment.WebhookTestSupport.header;
import static ph.quickdish.api.payment.WebhookTestSupport.post;
import static ph.quickdish.api.payment.WebhookTestSupport.refundUpdatedEvent;
import static ph.quickdish.api.payment.WebhookTestSupport.refundedEvent;

import java.net.http.HttpClient;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.payment.RefundItFixtures.Line;
import ph.quickdish.api.payment.RefundItFixtures.SeededOrder;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;
import ph.quickdish.api.tenant.StorePaymentCredentialsCommand;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * Refund webhooks, which are the provider's own answer and therefore authoritative: a verified
 * {@code payment.refunded} settles the row this product created for it, a {@code payment.refund.updated} carrying
 * {@code processing} leaves it waiting, a repeat changes nothing, a refund made in the provider's dashboard is
 * noted on the payment rather than invented, and an event whose body disagrees with the refund it claims to be
 * about moves no money at all.
 *
 * <p>The fixtures seed a {@code FAKE} payment because that is what the local stack uses; a webhook is only ever
 * looked up as PayMongo's ({@link WebhookCandidateLocator}), so every order here is restated as one.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class RefundWebhookIT {

    private static final String WEBHOOK = "/api/webhooks/paymongo/test";
    private static final String ORDERS = "/api/staff/v1/orders";
    private static final String JSON = "application/json";
    private static final String CASA_WEBHOOK_SECRET = "whsk_CasaRefundWebhookSecret0001";
    private static final String AZUL_WEBHOOK_SECRET = "whsk_AzulRefundWebhookSecret0001";
    /** An hour ago, so every method's refund window is open and the test does not rot with the calendar. */
    private static final Instant PAID_AT = Instant.now().minus(Duration.ofHours(1));

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @MockitoBean
    private PaymentGateway gateway;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private PaymentCredentialService credentials;
    @Autowired
    private PaymentWebhookWorker worker;
    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private StaffHttp http;
    private UUID casa;
    private UUID casaTable;
    private String admin;
    private SeededOrder order;
    private int sequence;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        reset(gateway);
        when(gateway.provider()).thenReturn("PAYMONGO");
        http = new StaffHttp(port);
        casa = RefundItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = RefundItFixtures.table(jdbc, casa, "Table 7");
        admin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        store(casa, "hook_casarefund1", "sk_test_CasaRefundKey00000000001", CASA_WEBHOOK_SECRET);
        sequence = 0;
        order = paidOrder(casa, casaTable);
    }

    // ------------------------------------------------------------------------------- settling our own refund

    @Test
    void aVerifiedRefundedEventSettlesTheRefundAndMovesThePaymentsCounters() {
        UUID refundId = requestedRefund(20_000, "ref_Settled000000001");

        assertThat(deliver(refunded("evt_Refund00000000000001", "ref_Settled000000001", "succeeded", 20_000)))
                .isEqualTo(200);
        assertThat(worker.drain()).isEqualTo(1);

        assertThat(statusOf(refundId)).isEqualTo("SUCCEEDED");
        assertThat(settledAtOf(refundId)).isNotNull();
        assertThat(refundedCentavos()).isEqualTo(20_000);
        assertThat(pendingCentavos()).isZero();
        assertThat(inboxStatusOf("evt_Refund00000000000001")).isEqualTo("PROCESSED");
        assertThat(resultOf("evt_Refund00000000000001")).isEqualTo("REFUND_SUCCEEDED");
    }

    @Test
    void aRefundUpdatedEventCarryingProcessingLeavesTheRefundWaiting() {
        UUID refundId = requestedRefund(20_000, "ref_Waiting000000001");

        assertThat(deliver(refundUpdated("evt_Refund00000000000002", "ref_Waiting000000001", "processing", 20_000)))
                .isEqualTo(200);
        assertThat(worker.drain()).isEqualTo(1);

        assertThat(statusOf(refundId)).isEqualTo("PENDING");
        assertThat(settledAtOf(refundId)).isNull();
        assertThat(pendingCentavos()).isEqualTo(20_000);
        assertThat(refundedCentavos()).isZero();
        assertThat(resultOf("evt_Refund00000000000002")).isEqualTo("REFUND_STILL_PENDING");
    }

    @Test
    void aFailedRefundEventReleasesTheHeldAmountAndRecordsWhy() {
        UUID refundId = requestedRefund(20_000, "ref_Failed0000000001");

        deliver(refunded("evt_Refund00000000000003", "ref_Failed0000000001", "failed", 20_000));
        assertThat(worker.drain()).isEqualTo(1);

        assertThat(statusOf(refundId)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("select failure_code from order_refunds where id = ?", String.class,
                refundId)).isEqualTo("PROVIDER_FAILED");
        assertThat(pendingCentavos()).isZero();
        assertThat(refundedCentavos()).isZero();
    }

    @Test
    void aSecondDeliveryOfTheSameSettlementChangesNothing() {
        UUID refundId = requestedRefund(20_000, "ref_Repeat0000000001");
        deliver(refunded("evt_Refund00000000000004", "ref_Repeat0000000001", "succeeded", 20_000));
        assertThat(worker.drain()).isEqualTo(1);

        // A second event id carrying the same settlement: the row is already terminal, which is authoritative.
        deliver(refunded("evt_Refund00000000000005", "ref_Repeat0000000001", "succeeded", 20_000));
        assertThat(worker.drain()).isEqualTo(1);

        assertThat(statusOf(refundId)).isEqualTo("SUCCEEDED");
        assertThat(refundedCentavos()).isEqualTo(20_000);
        assertThat(pendingCentavos()).isZero();
        assertThat(inboxStatusOf("evt_Refund00000000000005")).isEqualTo("PROCESSED");
        assertThat(resultOf("evt_Refund00000000000005")).isEqualTo("REFUND_ALREADY_SETTLED");
    }

    @Test
    void aRepeatOfOneEventIdIsStoredOnceAndSettledOnce() {
        UUID refundId = requestedRefund(20_000, "ref_OneEventId000001");
        byte[] body = refunded("evt_Refund00000000000006", "ref_OneEventId000001", "succeeded", 20_000);

        assertThat(deliver(body)).isEqualTo(200);
        assertThat(deliver(body)).isEqualTo(200);

        assertThat(jdbc.queryForObject("select count(*) from payment_webhook_events where provider_event_id = ?",
                Integer.class, "evt_Refund00000000000006")).isEqualTo(1);
        assertThat(worker.drain()).isEqualTo(1);
        assertThat(statusOf(refundId)).isEqualTo("SUCCEEDED");
        assertThat(refundedCentavos()).isEqualTo(20_000);
    }

    @Test
    void anEventForTheOtherEnvironmentIsAcknowledgedAndStoresNothing() {
        UUID refundId = requestedRefund(20_000, "ref_LiveMode00000001");
        byte[] body = refundedEvent("evt_Refund00000000000007", order.providerPaymentId(), "ref_LiveMode00000001",
                "succeeded", 20_000, true);

        WebhookTestSupport.Response response = send(body, CASA_WEBHOOK_SECRET);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{\"status\":\"ignored\"}");
        assertThat(inboxCount()).isZero();
        assertThat(worker.drain()).isZero();
        assertThat(statusOf(refundId)).isEqualTo("REQUESTED");
        assertThat(pendingCentavos()).isEqualTo(20_000);
    }

    @Test
    void aBadSignatureIsOneRefusalAndStoresNothing() {
        UUID refundId = requestedRefund(20_000, "ref_BadSignature0001");
        byte[] body = refunded("evt_Refund00000000000008", "ref_BadSignature0001", "succeeded", 20_000);

        WebhookTestSupport.Response response = send(body, "whsk_NotTheRightSecret000000001");

        assertThat(response.status()).isEqualTo(401);
        assertThat(inboxCount()).isZero();
        assertThat(statusOf(refundId)).isEqualTo("REQUESTED");
        assertThat(pendingCentavos()).isEqualTo(20_000);
    }

    // ------------------------------------------------------------------- the stored-event consistency check

    @Test
    void anEventWhoseRefundNamesAnotherPaymentSettlesNothing() {
        UUID refundId = requestedRefund(20_000, "ref_Disagree00000001");
        SeededOrder other = paidOrder(casa, casaTable);
        // The body says the refund belongs to the other order's payment, which is the payment the event is then
        // stored against; the refund it names belongs to ours.
        byte[] body = refundedEvent("evt_Refund00000000000009", other.providerPaymentId(), "ref_Disagree00000001",
                "succeeded", 20_000, false);

        assertThat(deliver(body)).isEqualTo(200);
        assertThat(worker.drain()).isEqualTo(1);

        assertThat(resultOf("evt_Refund00000000000009")).isEqualTo("REFUND_PAYMENT_MISMATCH");
        assertThat(inboxStatusOf("evt_Refund00000000000009")).isEqualTo("FAILED");
        assertThat(statusOf(refundId)).isEqualTo("REQUESTED");
        assertThat(pendingCentavos()).isEqualTo(20_000);
        assertThat(refundedCentavos()).isZero();
        assertThat(jdbc.queryForObject("select reconciliation_code from payments where id = ?", String.class,
                other.paymentId())).isNull();
    }

    @Test
    void anEventWhoseAmountDisagreesWithTheRefundSettlesNothing() {
        UUID refundId = requestedRefund(20_000, "ref_WrongAmount00001");

        deliver(refunded("evt_Refund00000000000010", "ref_WrongAmount00001", "succeeded", 19_000));
        assertThat(worker.drain()).isEqualTo(1);

        assertThat(resultOf("evt_Refund00000000000010")).isEqualTo("REFUND_AMOUNT_MISMATCH");
        assertThat(statusOf(refundId)).isEqualTo("REQUESTED");
        assertThat(pendingCentavos()).isEqualTo(20_000);
        assertThat(refundedCentavos()).isZero();
    }

    @Test
    void theAgreeingVersionOfBothEventShapesIsStored() {
        requestedRefund(20_000, "ref_Agreeing00000001");

        assertThat(deliver(refunded("evt_Refund00000000000011", "ref_Agreeing00000001", "processing", 20_000)))
                .isEqualTo(200);
        assertThat(deliver(refundUpdated("evt_Refund00000000000012", "ref_Agreeing00000001", "succeeded", 20_000)))
                .isEqualTo(200);

        assertThat(jdbc.queryForList("select provider_event_id from payment_webhook_events "
                + "order by received_at, id", String.class))
                .containsExactlyInAnyOrder("evt_Refund00000000000011", "evt_Refund00000000000012");
        assertThat(jdbc.queryForList("select payment_id from payment_webhook_events", UUID.class))
                .containsOnly(order.paymentId());
    }

    // --------------------------------------------------------------------------- an untracked refund (D15)

    @Test
    void aRefundMadeInTheProvidersDashboardIsNotedOnThePaymentRatherThanInvented() {
        assertThat(deliver(refunded("evt_Refund00000000000013", "ref_Untracked0000001", "succeeded", 45_000)))
                .isEqualTo(200);
        assertThat(worker.drain()).isEqualTo(1);

        assertThat(inboxStatusOf("evt_Refund00000000000013")).isEqualTo("PROCESSED");
        assertThat(resultOf("evt_Refund00000000000013")).isEqualTo("REFUND_UNTRACKED");
        assertThat(jdbc.queryForObject("select count(*) from order_refunds where order_id = ?", Integer.class,
                order.orderId())).isZero();
        Map<String, Object> payment = jdbc.queryForMap(
                "select reconciliation_code, reconciled_at, refunded_centavos, refund_pending_centavos "
                        + "from payments where id = ?", order.paymentId());
        assertThat(payment.get("reconciliation_code")).isEqualTo("EXTERNAL_REFUND");
        assertThat(payment.get("reconciled_at")).isNotNull();
        // The counters are a function of this product's own refunds, so the note is all that can be recorded.
        assertThat(((Number) payment.get("refunded_centavos")).longValue()).isZero();
        assertThat(((Number) payment.get("refund_pending_centavos")).longValue()).isZero();
    }

    @Test
    void theExternalRefundNoteReplacesAnExistingStaleUnpaidNote() {
        jdbc.update("update payments set reconciliation_code = 'STALE_UNPAID', reconciled_at = ? where id = ?",
                Timestamp.from(PAID_AT), order.paymentId());

        deliver(refunded("evt_Refund00000000000014", "ref_Untracked0000002", "succeeded", 45_000));
        assertThat(worker.drain()).isEqualTo(1);

        Map<String, Object> payment = jdbc.queryForMap(
                "select reconciliation_code, reconciled_at from payments where id = ?", order.paymentId());
        assertThat(payment.get("reconciliation_code")).isEqualTo("EXTERNAL_REFUND");
        assertThat((Timestamp) payment.get("reconciled_at")).isAfter(Timestamp.from(PAID_AT));
    }

    @Test
    void afterAnExternalRefundBothMoneyPathsAreRefusedWithoutTheGatewayBeingReached() {
        deliver(refunded("evt_Refund00000000000015", "ref_Untracked0000003", "succeeded", 45_000));
        assertThat(worker.drain()).isEqualTo(1);

        Response refund = http.post(ORDERS + "/" + order.orderId() + "/refunds", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), versionOf()));
        assertThat(refund.status()).isEqualTo(409);
        assertThat((String) refund.json("$.type")).endsWith("refund-unavailable");

        // The fulfilment leg is unconditional: the order is still cancelled, with no money leg at all (D47).
        Response cancel = http.post(ORDERS + "/" + order.orderId() + "/cancel", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"KITCHEN_ERROR"}
                """.formatted(UUID.randomUUID(), versionOf()));
        assertThat(cancel.status()).isIn(200, 202);
        assertThat((String) cancel.json("$.status")).isEqualTo("CANCELLED");
        assertThat((String) cancel.json("$.refundsUnavailable")).isEqualTo("EXTERNAL_REFUND");
        assertThat(jdbc.queryForObject("select count(*) from order_refunds where order_id = ?", Integer.class,
                order.orderId())).isZero();

        verify(gateway, never()).createRefund(any());
    }

    // ------------------------------------------------------------------------- the candidate lookup's scope

    @Test
    void thePaymentIdLookupFindsTheRightRestaurantAndNothingElse() {
        UUID azul = RefundItFixtures.restaurant(jdbc, "casa-azul-" + UUID.randomUUID());
        UUID azulTable = RefundItFixtures.table(jdbc, azul, "Table 9");
        store(azul, "hook_azulrefund1", "sk_test_AzulRefundKey00000000001", AZUL_WEBHOOK_SECRET);
        SeededOrder azulOrder = paidOrder(azul, azulTable);
        UUID ours = requestedRefund(20_000, "ref_OneTenantOnly001");

        // Signed with the other restaurant's secret and naming its payment: only that restaurant can be reached.
        WebhookTestSupport.Response response = send(refundedEvent("evt_Refund00000000000016",
                azulOrder.providerPaymentId(), "ref_OtherTenant00001", "succeeded", 20_000, false),
                AZUL_WEBHOOK_SECRET);
        assertThat(response.status()).isEqualTo(200);
        assertThat(worker.drain()).isEqualTo(1);

        assertThat(statusOf(ours)).isEqualTo("REQUESTED");
        assertThat(pendingCentavos()).isEqualTo(20_000);
        assertThat(jdbc.queryForObject("select reconciliation_code from payments where id = ?", String.class,
                order.paymentId())).isNull();
        assertThat(jdbc.queryForObject("select reconciliation_code from payments where id = ?", String.class,
                azulOrder.paymentId())).isEqualTo("EXTERNAL_REFUND");
        assertThat(jdbc.queryForList("select restaurant_id from payment_webhook_events", UUID.class))
                .containsExactly(azul);
    }

    @Test
    void anEventNamingAnotherRestaurantsPaymentCannotBeSignedWithThisOne() {
        UUID azul = RefundItFixtures.restaurant(jdbc, "casa-azul-" + UUID.randomUUID());
        UUID azulTable = RefundItFixtures.table(jdbc, azul, "Table 9");
        store(azul, "hook_azulrefund1", "sk_test_AzulRefundKey00000000001", AZUL_WEBHOOK_SECRET);
        SeededOrder azulOrder = paidOrder(azul, azulTable);

        // The body names the other restaurant's payment, so its secret is the one checked, and ours is not it.
        WebhookTestSupport.Response response = send(refundedEvent("evt_Refund00000000000017",
                azulOrder.providerPaymentId(), "ref_WrongTenant00001", "succeeded", 20_000, false),
                CASA_WEBHOOK_SECRET);

        assertThat(response.status()).isEqualTo(401);
        assertThat(inboxCount()).isZero();
        assertThat(jdbc.queryForObject("select reconciliation_code from payments where id = ?", String.class,
                azulOrder.paymentId())).isNull();
    }

    // --------------------------------------------------------------------------------------------- helpers

    private void store(UUID restaurantId, String endpointId, String secretKey, String webhookSecret) {
        credentials.store(new StorePaymentCredentialsCommand(restaurantId, "TEST", secretKey, endpointId,
                webhookSecret, List.of("card", "gcash")));
    }

    /**
     * One paid order of this restaurant, restated as a PayMongo payment: the webhook's candidate lookup is keyed
     * on the provider, and the fixtures seed the local stack's {@code FAKE} one.
     */
    private SeededOrder paidOrder(UUID restaurantId, UUID tableId) {
        SeededOrder seeded = RefundItFixtures.paidOrder(jdbc, restaurantId, tableId, ++sequence, PAID_AT,
                List.of(new Line("Chicken adobo", 2, 40_000), new Line("Soft drink", 1, 5_000)));
        jdbc.update("update payments set provider = 'PAYMONGO', "
                + "checkout_url = 'https://checkout.paymongo.com/' || provider_session_id where id = ?",
                seeded.paymentId());
        return seeded;
    }

    /** One refund of this order committed as {@code REQUESTED} with the provider's own id already known. */
    private UUID requestedRefund(long amountCentavos, String providerRefundId) {
        UUID refundId = UUID.randomUUID();
        UUID actor = jdbc.queryForObject("select id from staff_users where restaurant_id = ? limit 1", UUID.class,
                casa);
        jdbc.update("""
                with inserted as (
                    insert into order_refunds (id, restaurant_id, order_id, payment_id, resulting_snapshot_id,
                                               kind, status, amount_centavos, gross_centavos,
                                               merchant_discount_centavos, vat_exempt_centavos,
                                               statutory_discount_centavos, currency, reason_code, actor_id,
                                               client_request_id, provider, environment, provider_reason,
                                               provider_refund_id, requested_at, next_attempt_at, created_at,
                                               updated_at)
                    values (?, ?, ?, ?, ?, 'AMOUNT', 'REQUESTED', ?, ?, 0, 0, 0, 'PHP', 'WRONG_ORDER', ?, ?,
                            'PAYMONGO', 'TEST', 'others', ?, now(), now(), now(), now())
                 returning amount_centavos
                )
                update payments p
                   set refund_pending_centavos = p.refund_pending_centavos + i.amount_centavos,
                       updated_at = now()
                  from inserted i
                 where p.id = ?
                """, refundId, casa, order.orderId(), order.paymentId(), order.snapshotId(), amountCentavos,
                amountCentavos, actor, UUID.randomUUID(), providerRefundId, order.paymentId());
        return refundId;
    }

    private byte[] refunded(String eventId, String providerRefundId, String status, long amountCentavos) {
        return refundedEvent(eventId, order.providerPaymentId(), providerRefundId, status, amountCentavos, false);
    }

    private byte[] refundUpdated(String eventId, String providerRefundId, String status, long amountCentavos) {
        return refundUpdatedEvent(eventId, order.providerPaymentId(), providerRefundId, status, amountCentavos,
                false);
    }

    private int deliver(byte[] body) {
        return send(body, CASA_WEBHOOK_SECRET).status();
    }

    private WebhookTestSupport.Response send(byte[] body, String secret) {
        return post(client, port, WEBHOOK, body, header(body, secret, Instant.now(), PaymentEnvironment.TEST),
                JSON);
    }

    private String statusOf(UUID refundId) {
        return jdbc.queryForObject("select status from order_refunds where id = ?", String.class, refundId);
    }

    private Timestamp settledAtOf(UUID refundId) {
        return jdbc.queryForObject("select settled_at from order_refunds where id = ?", Timestamp.class, refundId);
    }

    private long refundedCentavos() {
        return jdbc.queryForObject("select refunded_centavos from payments where id = ?", Long.class,
                order.paymentId());
    }

    private long pendingCentavos() {
        return jdbc.queryForObject("select refund_pending_centavos from payments where id = ?", Long.class,
                order.paymentId());
    }

    private int inboxCount() {
        return jdbc.queryForObject("select count(*) from payment_webhook_events", Integer.class);
    }

    private String inboxStatusOf(String eventId) {
        return jdbc.queryForObject("select status from payment_webhook_events where provider_event_id = ?",
                String.class, eventId);
    }

    private String resultOf(String eventId) {
        return jdbc.queryForObject("select result_code from payment_webhook_events where provider_event_id = ?",
                String.class, eventId);
    }

    private long versionOf() {
        return jdbc.queryForObject("select version from orders where id = ?", Long.class, order.orderId());
    }
}
