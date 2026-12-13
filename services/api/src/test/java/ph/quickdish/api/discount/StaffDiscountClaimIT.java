package ph.quickdish.api.discount;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.StartCheckoutCommand;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class StaffDiscountClaimIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PATH = "/api/staff/v1/discount-claims";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CheckoutService checkout;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private UUID restaurantId;
    private UUID otherRestaurantId;
    private UUID productId;
    private TableResolution table;
    private String admin;
    private String kitchen;
    private String otherAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        restaurantId = restaurant("casa-verde", "Casa Verde");
        otherRestaurantId = restaurant("casa-azul", "Casa Azul");
        table = table(restaurantId, "Casa Verde", "casa-verde", "Table 7");
        productId = product(restaurantId, category(restaurantId), 112_000);
        admin = token(restaurantId, "ADMIN");
        kitchen = token(restaurantId, "KITCHEN");
        otherAdmin = token(otherRestaurantId, "ADMIN");
    }

    @Test
    void adminListsReadsAndVerifiesAPendingClaimIdempotently() {
        PendingCheckout pending = claimed("claim-1", StatutoryClaimType.SENIOR_CITIZEN,
                "Juan Dela Cruz", "NCSC", "NCSC-12345678");
        UUID claimId = claimId(pending.orderId());

        Response list = send("GET", PATH + "?status=PENDING&page=0&size=20", null, admin);
        assertThat(list.status()).isEqualTo(200);
        assertThat(list.<List<String>>json("$.items[*].id")).containsExactly(claimId.toString());
        assertThat(list.<String>json("$.items[0].customerName")).isEqualTo("Juan Dela Cruz");
        assertThat(list.<String>json("$.items[0].idReferenceMasked")).isEqualTo("••••5678");
        assertThat(list.body()).doesNotContain("NCSC-12345678");

        Response detail = send("GET", PATH + "/" + claimId, null, admin);
        assertThat(detail.status()).isEqualTo(200);
        assertThat(detail.<String>json("$.orderNumber")).isEqualTo(pending.orderNumber());
        assertThat(detail.<String>json("$.tableNumber")).isEqualTo("Table 7");
        assertThat(detail.<String>json("$.chairNumber")).isEqualTo("Chair 01");
        assertThat(detail.<Number>json("$.calculation.grossCentavos").longValue()).isEqualTo(112_000L);
        assertThat(detail.<Number>json("$.payableCentavos").longValue()).isEqualTo(80_000L);
        assertThat(detail.<List<String>>json("$.items[*].name")).containsExactly("Meal");
        // What verifying will grant, and what the alternative would have cost, before the decision is made.
        assertThat(detail.<String>json("$.calculation.selection.selectedOption")).isEqualTo("STATUTORY");
        assertThat(detail.<String>json("$.calculation.selection.reason")).isEqualTo("STATUTORY_LOWER_PAYABLE");
        assertThat(detail.<Number>json("$.calculation.selection.merchantPayableCentavos").longValue())
                .isEqualTo(112_000L);
        assertThat(detail.<Number>json("$.calculation.selection.statutoryPayableCentavos").longValue())
                .isEqualTo(80_000L);
        assertThat(detail.<Boolean>json("$.calculation.selection.provisional")).isTrue();
        assertThat(detail.<String>json("$.calculation.selection.customerPreference"))
                .as("a claimant who stated no preference records BEST").isEqualTo("BEST");

        Response verified = send("POST", PATH + "/" + claimId + "/verify", "{\"expectedVersion\":0}", admin);
        assertThat(verified.status()).isEqualTo(200);
        assertThat(verified.<String>json("$.status")).isEqualTo("VERIFIED");
        assertThat(verified.<Number>json("$.version").longValue()).isEqualTo(1L);
        assertThat(verified.<Number>json("$.calculation.payableCentavos").longValue()).isEqualTo(80_000L);
        assertThat(jdbc.queryForObject("select total_centavos from orders where id = ?", Long.class,
                pending.orderId())).isEqualTo(80_000L);

        Response repeated = send("POST", PATH + "/" + claimId + "/verify", "{\"expectedVersion\":0}", admin);
        assertThat(repeated.status()).isEqualTo(200);
        assertThat(repeated.<Number>json("$.version").longValue()).isEqualTo(1L);
        assertThat(send("POST", PATH + "/" + claimId + "/reject",
                "{\"expectedVersion\":1,\"reason\":\"Not valid\"}", admin).status()).isEqualTo(409);
    }

    @Test
    void rejectionRequiresReasonAndExpectedVersionThenRestoresRegularTotal() {
        PendingCheckout pending = claimed("claim-2", StatutoryClaimType.PWD,
                "Maria Santos", "PWD_ID", "PWD-87654321");
        UUID claimId = claimId(pending.orderId());

        assertThat(send("POST", PATH + "/" + claimId + "/reject",
                "{\"expectedVersion\":0,\"reason\":\" \"}", admin).status()).isEqualTo(400);
        assertThat(send("POST", PATH + "/" + claimId + "/reject",
                "{\"expectedVersion\":9,\"reason\":\"ID could not be verified\"}", admin).status())
                .isEqualTo(409);

        Response rejected = send("POST", PATH + "/" + claimId + "/reject",
                "{\"expectedVersion\":0,\"reason\":\"ID could not be verified\"}", admin);
        assertThat(rejected.status()).isEqualTo(200);
        assertThat(rejected.<String>json("$.status")).isEqualTo("REJECTED");
        assertThat(rejected.<String>json("$.rejectionReason")).isEqualTo("ID could not be verified");
        assertThat(rejected.<Number>json("$.calculation.payableCentavos").longValue()).isEqualTo(112_000L);

        Response repeated = send("POST", PATH + "/" + claimId + "/reject",
                "{\"expectedVersion\":0,\"reason\":\"ID could not be verified\"}", admin);
        assertThat(repeated.status()).isEqualTo(200);
        assertThat(repeated.<Number>json("$.version").longValue()).isEqualTo(1L);
    }

    @Test
    void claimReviewIsAdminOnlyAndTenantScoped() {
        PendingCheckout pending = claimed("claim-3", StatutoryClaimType.PWD,
                "Maria Santos", "PWD_ID", "PWD-11112222");
        UUID claimId = claimId(pending.orderId());

        assertThat(send("GET", PATH, null, null).status()).isEqualTo(401);
        assertThat(send("GET", PATH, null, kitchen).status()).isEqualTo(403);
        assertThat(send("GET", PATH + "/" + claimId, null, otherAdmin).status()).isEqualTo(404);
        assertThat(send("POST", PATH + "/" + claimId + "/verify",
                "{\"expectedVersion\":0}", otherAdmin).status()).isEqualTo(404);
    }

    @Test
    void pendingClaimsArePagedNewestFirstWithStableIdTieBreak() {
        PendingCheckout older = claimed("claim-old", StatutoryClaimType.SENIOR_CITIZEN,
                "Older Customer", "NCSC", "NCSC-00001111");
        PendingCheckout newer = claimed("claim-new", StatutoryClaimType.PWD,
                "Newer Customer", "PWD_ID", "PWD-00002222");

        Response first = send("GET", PATH + "?status=PENDING&page=0&size=1", null, admin);
        Response second = send("GET", PATH + "?status=PENDING&page=1&size=1", null, admin);

        assertThat(first.<String>json("$.items[0].orderId")).isEqualTo(newer.orderId().toString());
        assertThat(second.<String>json("$.items[0].orderId")).isEqualTo(older.orderId().toString());
        assertThat(first.<Number>json("$.totalElements").intValue()).isEqualTo(2);
        assertThat(first.<Number>json("$.totalPages").intValue()).isEqualTo(2);
    }

    private PendingCheckout claimed(String key, StatutoryClaimType type, String name, String idType, String id) {
        StartCheckoutCommand.StatutoryClaim claim = new StartCheckoutCommand.StatutoryClaim(type, name, idType, id);
        return checkout.start(new StartCheckoutCommand(table, UUID.nameUUIDFromBytes(key.getBytes()),
                new CheckoutItems(List.of(new CheckoutItems.Line(productId, 1, null, List.of()))), claim));
    }

    private UUID claimId(UUID orderId) {
        return jdbc.queryForObject("select id from statutory_claims where order_id = ?", UUID.class, orderId);
    }

    private Response send(String method, String path, String body, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:%d%s".formatted(port, path)))
                .timeout(Duration.ofSeconds(30));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body(), response.headers());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String token(UUID tenant, String role) {
        return StaffTestTokens.issueFor(jwtService, jdbc, tenant, List.of(role));
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private TableResolution table(UUID tenant, String restaurantName, String slug, String label) {
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, ?, sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, tenant, label);
        UUID chairId = UUID.randomUUID();
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, ordering_enabled, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext, "
                + "scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, "
                + "sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                chairId, tenant, tableId);
        return new TableResolution(new TenantId(tenant), tableId, label, chairId, "Chair 01", true,
                restaurantName, slug);
    }

    private UUID category(UUID tenant) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", id, tenant);
        return id;
    }

    private UUID product(UUID tenant, UUID categoryId, long price) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, display_position, "
                + "available) values (?, ?, ?, 'Meal', ?, 0, true)", id, tenant, categoryId, price);
        return id;
    }

    private record Response(int status, String body, HttpHeaders headers) {
        <T> T json(String path) {
            return JsonPath.read(body, path);
        }
    }
}
