package ph.quickdish.api.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.diningtable.SceneToken;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.OrderingHttpClient.Response;

/**
 * What a paused restaurant does, through the real routes: the menu stays readable, the three routes that can create
 * or advance an order's money path refuse with {@code 423}, and nothing that was already being paid is disturbed.
 *
 * <p>It runs on the fake gateway of the local end-to-end profile, so a checkout produces a real hosted session and a
 * payment can really be settled without a PayMongo account or a network call.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "local-e2e"})
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
// Every request comes from the loopback address, so the class looks like one diner to the rate limiter; the budgets
// are RateLimitIT's subject, not this class's.
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class OrderingPausedIT {

    private static final String FAKE_BASE = "http://localhost:4173/fake-checkout";
    private static final String PAUSED_TYPE = "urn:quickdish:problem:ordering-paused";
    private static final String DEFAULT_MESSAGE =
            "The restaurant has paused new orders. Please ask a staff member for help.";
    private static final String NOTE = "We're catching up on orders. Back in 15 minutes.";
    private static final String E2E_SECRET = "test-e2e-server-secret-123456789";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @DynamicPropertySource
    static void fakeGateway(DynamicPropertyRegistry registry) {
        registry.add("quickdish.payment.gateway", () -> "fake");
        registry.add("quickdish.payment.fake.checkout-base-url", () -> FAKE_BASE);
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SceneTokenService scenes;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private ph.quickdish.api.common.web.PublicRateLimitFilter publicRateLimit;
    @LocalServerPort
    private int port;

    private OrderingHttpClient api;
    private UUID restaurantId;
    private String scene;
    private String admin;
    private UUID dish;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        // Every test runs from the same loopback address, so scene-failure budgets must not carry over.
        publicRateLimit.reset();
        api = new OrderingHttpClient(port);
        restaurantId = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-verde', 'Casa Verde', true)",
                restaurantId);
        SceneToken token = scenes.issue();
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, scene_token_key_version, "
                + "scene_token_nonce, scene_token_ciphertext) values (?, ?, 'Table 7', ?, 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, restaurantId, token.hash());
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, ordering_enabled, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext, "
                + "scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, ?, 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                UUID.randomUUID(), restaurantId, tableId, token.hash());
        scene = token.value();
        UUID category = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", category, restaurantId);
        dish = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, display_position, "
                + "available) values (?, ?, ?, 'Adobo', 15000, 0, true)", dish, restaurantId, category);
        admin = StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of("ADMIN"));
    }

    // ------------------------------------------------------------------------------------- the menu is not blocked

    @Test
    void thePausedMenuIsStillReadableAndCarriesTheRestaurantsOwnMessage() {
        pause(NOTE);

        Response menu = api.get(menuPath());

        assertThat(menu.status()).as(menu.body()).isEqualTo(200);
        assertThat(menu.<Boolean>json("$.ordering.acceptingOrders")).isFalse();
        assertThat(menu.<String>json("$.ordering.message")).isEqualTo(NOTE);
        assertThat(menu.<List<String>>json("$.categories[0].products[*].name")).containsExactly("Adobo");
        assertThat(menu.<String>json("$.hours.timeZone")).isEqualTo("Asia/Manila");
    }

    @Test
    void anOpenRestaurantPublishesNoPausedMessageAtAll() {
        Response menu = api.get(menuPath());

        assertThat(menu.<Boolean>json("$.ordering.acceptingOrders")).isTrue();
        assertThat((Object) menu.json("$.ordering.message")).isNull();
    }

    @Test
    void aPauseWithoutANoteTellsTheDinerTheDefaultSentence() {
        pause(null);

        assertThat(api.get(menuPath()).<String>json("$.ordering.message")).isEqualTo(DEFAULT_MESSAGE);
        Response refused = checkout("req-default");
        assertThat(refused.status()).isEqualTo(423);
        assertThat(refused.<String>json("$.detail")).isEqualTo(DEFAULT_MESSAGE);
    }

    // ------------------------------------------------------------------------------------------------- checkout

    @Test
    void checkoutIsRefusedWith423AndNothingIsCreated(CapturedOutput output) {
        pause(NOTE);

        Response refused = checkout("req-1");

        assertThat(refused.status()).as(refused.body()).isEqualTo(423);
        assertThat(refused.header("Content-Type")).startsWith("application/problem+json");
        assertThat(refused.<String>json("$.type")).isEqualTo(PAUSED_TYPE);
        assertThat(refused.<String>json("$.detail")).isEqualTo(NOTE);
        assertThat(refused.<Number>json("$.status").intValue()).isEqualTo(423);
        assertThat(refused.body()).doesNotContain(restaurantId.toString()).doesNotContain("paused=")
                .doesNotContain("accepting_orders");
        assertThat(count("orders")).isZero();
        assertThat(count("payments")).isZero();
        assertThat(count("restaurant_daily_order_counters")).as("no order number was consumed").isZero();
        assertThat(count("promotion_reservations")).isZero();
        assertThat(count("statutory_claims")).isZero();
        assertThat(output.getAll()).contains("Checkout refused: ordering is paused");
    }

    @Test
    void theQuoteIsRefusedWithTheSameProblemAndPricesNothing() {
        pause(NOTE);

        Response refused = api.send("POST", "/api/public/v1/tables/" + scene + "/quote", null,
                "{\"items\":[{\"productId\":\"" + dish + "\",\"quantity\":2}]}", Map.of());

        assertThat(refused.status()).as(refused.body()).isEqualTo(423);
        assertThat(refused.<String>json("$.type")).isEqualTo(PAUSED_TYPE);
        assertThat(refused.<String>json("$.detail")).isEqualTo(NOTE);
        assertThat(refused.body()).doesNotContain("grossCentavos").doesNotContain("postPromotionSubtotalCentavos");
        assertThat(count("orders")).isZero();
    }

    @Test
    void aCheckoutRepeatedWithTheKeyOfAnOrderCreatedBeforeThePauseStillReturnsThatOrder() {
        Response created = checkout("req-replay");
        assertThat(created.status()).as(created.body()).isEqualTo(201);

        pause(NOTE);
        Response replay = checkout("req-replay");

        assertThat(replay.status()).as(replay.body()).isEqualTo(200);
        assertThat(replay.<String>json("$.orderPublicId")).isEqualTo(created.<String>json("$.orderPublicId"));
        assertThat(replay.<String>json("$.orderAccessToken")).isEqualTo(created.<String>json("$.orderAccessToken"));
        assertThat(replay.<String>json("$.checkoutUrl")).isEqualTo(created.<String>json("$.checkoutUrl"));
        assertThat(count("orders")).as("a replay creates nothing").isEqualTo(1);
        assertThat(count("payments")).isEqualTo(1);
    }

    @Test
    void resumingLetsTheNextOrderThrough() {
        pause(NOTE);
        assertThat(checkout("req-while-paused").status()).isEqualTo(423);

        Response resumed = resume();

        assertThat(resumed.status()).as(resumed.body()).isEqualTo(200);
        assertThat(resumed.<Boolean>json("$.acceptingOrders")).isTrue();
        Response created = checkout("req-after-resume");
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(count("orders")).isEqualTo(1);
        assertThat(api.get(menuPath()).<Boolean>json("$.ordering.acceptingOrders")).isTrue();
    }

    // ------------------------------------------------------------------------------- an order already being paid

    @Test
    void paymentStartForAnOrderThatAlreadyHasASessionAnswersWithTheSameSession() {
        Response created = checkout("req-paying");
        String publicId = created.json("$.orderPublicId");
        String token = created.json("$.orderAccessToken");
        pause(NOTE);

        Response start = paymentStart(publicId, token);

        assertThat(start.status()).as(start.body()).isEqualTo(200);
        assertThat(start.<String>json("$.checkoutUrl")).isEqualTo(created.<String>json("$.checkoutUrl"));
        assertThat(count("payments")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from payments", String.class)).isEqualTo("PENDING");
    }

    @Test
    void paymentStartForAnOrderWithNoSessionYetIsRefused(CapturedOutput output) {
        Response created = checkout("req-no-session");
        String publicId = created.json("$.orderPublicId");
        String token = created.json("$.orderAccessToken");
        // The state a provider timeout leaves behind: an order that is payable and a payment that never got a
        // session. Starting payment now would have to create one, which is exactly what the pause forbids.
        jdbc.update("update payments set status = 'CREATING', provider_session_id = null, checkout_url = null, "
                + "last_failure_code = 'TIMEOUT'");
        pause(NOTE);

        Response refused = paymentStart(publicId, token);

        assertThat(refused.status()).as(refused.body()).isEqualTo(423);
        assertThat(refused.<String>json("$.type")).isEqualTo(PAUSED_TYPE);
        assertThat(refused.<String>json("$.detail")).isEqualTo(NOTE);
        assertThat(jdbc.queryForObject("select provider_session_id from payments", String.class)).isNull();
        assertThat(output.getAll()).contains("Payment start refused: ordering is paused");

        resume();
        Response allowed = paymentStart(publicId, token);
        assertThat(allowed.status()).as(allowed.body()).isEqualTo(200);
        assertThat(allowed.<String>json("$.checkoutUrl")).startsWith(FAKE_BASE);
    }

    @Test
    void aPaymentStartedBeforeThePauseStillSettlesAndItsOrderReachesTheKitchen() {
        Response created = checkout("req-settling");
        String publicId = created.json("$.orderPublicId");
        String token = created.json("$.orderAccessToken");
        String sessionId = jdbc.queryForObject("select provider_session_id from payments", String.class);
        pause(NOTE);

        Response settled = api.send("POST", "/api/test/v1/payments/" + sessionId + "/complete", null, null,
                Map.of("X-E2E-Secret", E2E_SECRET));

        assertThat(settled.status()).as(settled.body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select status from payments", String.class)).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("select status from orders", String.class)).isEqualTo("NEW");

        Response kitchen = api.staff("GET", "/api/staff/v1/kitchen/orders", admin, null);
        String orderNumber = jdbc.queryForObject("select order_number from orders", String.class);
        assertThat(kitchen.status()).as(kitchen.body()).isEqualTo(200);
        assertThat(kitchen.body()).as("a paused restaurant still has to cook what it was paid for")
                .contains(orderNumber);

        Response status = api.send("GET", "/api/public/v1/orders/" + publicId, null, null,
                Map.of("X-Order-Token", token));
        assertThat(status.status()).isEqualTo(200);
        assertThat(status.<String>json("$.status")).isEqualTo("NEW");
    }

    @Test
    void theOrderStatusRouteIsNeverRefusedByAPause() {
        Response created = checkout("req-status");
        String publicId = created.json("$.orderPublicId");
        String token = created.json("$.orderAccessToken");
        pause(NOTE);

        Response status = api.send("GET", "/api/public/v1/orders/" + publicId, null, null,
                Map.of("X-Order-Token", token));

        assertThat(status.status()).as(status.body()).isEqualTo(200);
        assertThat(status.<String>json("$.status")).isEqualTo("AWAITING_PAYMENT");
    }

    // ----------------------------------------------------------------------------------- the pause/order race

    @Test
    void aPauseAndACheckoutThatCrossNeverLeaveAnOrderTheRestaurantRefused() throws Exception {
        // Four, because one address and one scene may hold at most five public requests at a time before the
        // scene-failure limiter answers 429; that budget is RateLimitIT's subject, not this test's.
        int rounds = 4;
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Response>> work = new ArrayList<>();
        for (int i = 0; i < rounds; i++) {
            String key = "req-race-" + i;
            work.add(() -> {
                start.await();
                return checkout(key);
            });
        }
        work.add(() -> {
            start.await();
            return pause(NOTE);
        });

        List<Response> outcomes = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(work.size())) {
            List<Future<Response>> futures = work.stream().map(pool::submit).toList();
            start.countDown();
            for (Future<Response> future : futures) {
                outcomes.add(future.get());
            }
        }

        List<Response> checkouts = outcomes.subList(0, rounds);
        long accepted = checkouts.stream().filter(response -> response.status() == 201).count();
        long refused = checkouts.stream().filter(response -> response.status() == 423).count();
        assertThat(accepted + refused).as("every checkout either stored an order or was refused: %s",
                checkouts.stream().map(Response::status).toList()).isEqualTo(rounds);
        assertThat(count("orders")).as("exactly the accepted checkouts left an order").isEqualTo((int) accepted);
        assertThat(count("payments")).isEqualTo((int) accepted);
        for (Response response : checkouts) {
            if (response.status() == 423) {
                assertThat(response.<String>json("$.type")).isEqualTo(PAUSED_TYPE);
            }
        }
        assertThat(jdbc.queryForObject("select accepting_orders from restaurants", Boolean.class)).isFalse();
        assertThat(checkout("req-after-race").status()).as("the pause holds once it has committed").isEqualTo(423);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private String menuPath() {
        return "/api/public/v1/tables/" + scene + "/menu";
    }

    private Response checkout(String key) {
        String clientRequestId = UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .toString();
        return api.send("POST", "/api/public/v1/tables/" + scene + "/checkout", null,
                "{\"clientRequestId\":\"" + clientRequestId + "\",\"items\":[{\"productId\":\"" + dish
                        + "\",\"quantity\":1}]}", Map.of());
    }

    private Response paymentStart(String publicId, String token) {
        return api.send("POST", "/api/public/v1/orders/" + publicId + "/payment", null, null,
                Map.of("X-Order-Token", token));
    }

    private Response pause(String note) {
        Response paused = api.staff("POST", "/api/staff/v1/settings/ordering/pause", admin,
                note == null ? "{}" : "{\"note\":\"" + note + "\"}");
        assertThat(paused.status()).as(paused.body()).isEqualTo(200);
        return paused;
    }

    private Response resume() {
        return api.staff("POST", "/api/staff/v1/settings/ordering/resume", admin, null);
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }
}
