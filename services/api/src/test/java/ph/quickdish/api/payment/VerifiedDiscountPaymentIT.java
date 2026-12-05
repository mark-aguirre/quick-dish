package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.ordering.PayableOrder;
import ph.quickdish.api.ordering.PayableOrderService;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.ordering.StartCheckoutCommand;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "local-e2e"})
@Testcontainers
class VerifiedDiscountPaymentIT {

    private static final String FAKE_BASE = "http://localhost:4173/fake-checkout";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @DynamicPropertySource
    static void fake(DynamicPropertyRegistry registry) {
        registry.add("quickdish.payment.gateway", () -> "fake");
        registry.add("quickdish.payment.fake.checkout-base-url", () -> FAKE_BASE);
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CheckoutService checkout;
    @Autowired
    private StatutoryDiscountService discounts;
    @Autowired
    private PayableOrderService payableOrders;
    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private UUID restaurantId;
    private UUID productId;
    private TableResolution table;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        restaurantId = restaurant();
        table = table(restaurantId);
        productId = product(restaurantId, category(restaurantId));
    }

    @Test
    void pendingClaimCannotStartPaymentAndWrongTokenIsNonDisclosing() {
        PendingCheckout pending = claimed("pending", StatutoryClaimType.PWD);

        assertThat(startPayment(pending, pending.orderToken()).status()).isEqualTo(409);
        assertThat(startPayment(pending, "x".repeat(43)).status()).isEqualTo(404);
        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select frozen_calculation_snapshot_id from orders where id = ?",
                UUID.class, pending.orderId())).isNull();
    }

    @Test
    void verifiedClaimFreezesTheDiscountedSnapshotAndReusesOneProviderSession() {
        PendingCheckout pending = claimed("verified", StatutoryClaimType.SENIOR_CITIZEN);
        UUID claimId = claimId(pending.orderId());
        discounts.verify(new TenantId(restaurantId), claimId, 0, UUID.randomUUID());

        Response first = startPayment(pending, pending.orderToken());
        Response repeated = startPayment(pending, pending.orderToken());

        assertThat(first.status()).isEqualTo(200);
        assertThat(first.<String>json("$.state")).isEqualTo("READY_FOR_PAYMENT");
        assertThat(first.<Number>json("$.amountCentavos").longValue()).isEqualTo(80_000L);
        assertThat(repeated.<String>json("$.checkoutUrl")).isEqualTo(first.<String>json("$.checkoutUrl"));
        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class)).isEqualTo(1);

        Map<String, Object> binding = jdbc.queryForMap("""
                select p.amount_centavos, p.calculation_snapshot_id,
                       o.current_calculation_snapshot_id, o.frozen_calculation_snapshot_id
                  from payments p join orders o on o.id = p.order_id
                 where p.order_id = ?
                """, pending.orderId());
        assertThat(((Number) binding.get("amount_centavos")).longValue()).isEqualTo(80_000L);
        assertThat(binding.get("calculation_snapshot_id"))
                .isEqualTo(binding.get("current_calculation_snapshot_id"))
                .isEqualTo(binding.get("frozen_calculation_snapshot_id"));

        PayableOrder payable = payableOrders.find(new TenantId(restaurantId), pending.orderId()).orElseThrow();
        assertThat(payable.calculationSnapshotId()).isEqualTo(binding.get("calculation_snapshot_id"));
        assertThat(payable.lines()).singleElement().satisfies(line -> {
            assertThat(line.name()).contains(pending.orderNumber());
            assertThat(line.quantity()).isEqualTo(1);
            assertThat(line.unitAmountCentavos()).isEqualTo(80_000L).isPositive();
        });
        assertThatThrownBy(() -> discounts.reject(new TenantId(restaurantId), claimId, 1,
                UUID.randomUUID(), "Changed mind")).isInstanceOf(ApiProblemException.class);
    }

    /** V12: the payment binds the snapshot the selection explains, and none exists while the claim is pending. */
    @Test
    void thePaymentBindsTheFrozenSnapshotTheSelectionExplains() {
        PendingCheckout pending = claimed("binding", StatutoryClaimType.SENIOR_CITIZEN);
        UUID claimId = claimId(pending.orderId());

        assertThat(startPayment(pending, pending.orderToken()).status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class))
                .as("no payment session exists while the claim is PENDING").isZero();

        discounts.verify(new TenantId(restaurantId), claimId, 0, UUID.randomUUID());
        assertThat(startPayment(pending, pending.orderToken()).status()).isEqualTo(200);

        Map<String, Object> binding = jdbc.queryForMap("""
                select p.calculation_snapshot_id, o.frozen_calculation_snapshot_id, d.selected_option,
                       d.provisional, d.statutory_payable_centavos
                  from payments p
                  join orders o on o.restaurant_id = p.restaurant_id and o.id = p.order_id
                  join order_discount_selections d
                    on d.restaurant_id = p.restaurant_id and d.snapshot_id = p.calculation_snapshot_id
                 where p.order_id = ?
                """, pending.orderId());
        assertThat(binding.get("calculation_snapshot_id"))
                .isEqualTo(binding.get("frozen_calculation_snapshot_id"));
        assertThat(binding.get("selected_option")).isEqualTo("STATUTORY");
        assertThat(binding.get("provisional")).isEqualTo(false);
        assertThat(((Number) binding.get("statutory_payable_centavos")).longValue()).isEqualTo(80_000L);
    }

    @Test
    void rejectedClaimStartsPaymentForTheRegularStoredAmount() {
        PendingCheckout pending = claimed("rejected", StatutoryClaimType.PWD);
        UUID claimId = claimId(pending.orderId());
        discounts.reject(new TenantId(restaurantId), claimId, 0, UUID.randomUUID(), "Not verified");

        Response payment = startPayment(pending, pending.orderToken());

        assertThat(payment.status()).isEqualTo(200);
        assertThat(payment.<Number>json("$.amountCentavos").longValue()).isEqualTo(112_000L);
        assertThat(jdbc.queryForObject("select amount_centavos from payments where order_id = ?",
                Long.class, pending.orderId())).isEqualTo(112_000L);
    }

    @Test
    void decisionAndPaymentRaceNeverPaysAPendingOrChangedSnapshot() throws Exception {
        PendingCheckout pending = claimed("race", StatutoryClaimType.SENIOR_CITIZEN);
        UUID claimId = claimId(pending.orderId());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Object> decide = () -> discounts.verify(new TenantId(restaurantId), claimId, 0,
                    UUID.randomUUID());
            Callable<Response> pay = () -> startPayment(pending, pending.orderToken());
            Future<Object> decision = pool.submit(decide);
            Future<Response> payment = pool.submit(pay);

            decision.get();
            int firstStatus = payment.get().status();
            assertThat(firstStatus).isIn(200, 409);
            Response finalPayment = firstStatus == 200 ? startPayment(pending, pending.orderToken())
                    : startPayment(pending, pending.orderToken());
            assertThat(finalPayment.status()).isEqualTo(200);
            assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select amount_centavos from payments", Long.class)).isEqualTo(80_000L);
            assertThat(jdbc.queryForObject("""
                    select p.calculation_snapshot_id = o.frozen_calculation_snapshot_id
                      from payments p join orders o on o.id = p.order_id
                    """, Boolean.class)).isTrue();
        } finally {
            pool.shutdownNow();
        }
    }

    private PendingCheckout claimed(String key, StatutoryClaimType type) {
        return checkout.start(new StartCheckoutCommand(table,
                UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)),
                new CheckoutItems(List.of(new CheckoutItems.Line(productId, 1, null, List.of()))),
                new StartCheckoutCommand.StatutoryClaim(type, "Juan Dela Cruz", "ID", "ID-12345678")));
    }

    private UUID claimId(UUID orderId) {
        return jdbc.queryForObject("select id from statutory_claims where order_id = ?", UUID.class, orderId);
    }

    private Response startPayment(PendingCheckout pending, String token) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(
                        "http://127.0.0.1:%d/api/public/v1/orders/%s/payment".formatted(port, pending.publicId())))
                .timeout(Duration.ofSeconds(30))
                .header("X-Order-Token", token)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private UUID restaurant() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-verde', 'Casa Verde', true)", id);
        return id;
    }

    private TableResolution table(UUID tenant) {
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, 'Table 7', sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, tenant);
        UUID chairId = UUID.randomUUID();
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, ordering_enabled, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext, "
                + "scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, "
                + "sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                chairId, tenant, tableId);
        return new TableResolution(new TenantId(tenant), tableId, "Table 7", chairId, "Chair 01", true,
                "Casa Verde", "casa-verde");
    }

    private UUID category(UUID tenant) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", id, tenant);
        return id;
    }

    private UUID product(UUID tenant, UUID category) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, display_position, "
                + "available) values (?, ?, ?, 'Meal', 112000, 0, true)", id, tenant, category);
        return id;
    }

    private record Response(int status, String body) {
        <T> T json(String path) {
            return JsonPath.read(body, path);
        }
    }
}
