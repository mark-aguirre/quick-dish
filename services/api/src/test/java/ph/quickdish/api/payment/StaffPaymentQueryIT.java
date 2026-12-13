package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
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
import ph.quickdish.api.kitchen.KitchenFixtures;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.kitchen.KitchenFixtures.Seeded;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.kitchen.StaffHttp.Response;

/**
 * The staff payment list over real HTTP: administrators only, tenant scope, paging, allowlisted filters, stable order,
 * masked provider identifiers, and nothing that opens a checkout or reveals a credential or webhook payload.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class StaffPaymentQueryIT {

    private static final String PAYMENTS = "/api/staff/v1/payments";
    private static final Instant DAY = Instant.parse("2026-03-23T02:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casaId;
    private UUID azulId;
    private UUID casaTable;
    private UUID azulTable;
    private String casaAdmin;
    private String casaKitchen;
    private int sequence;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casaId = KitchenFixtures.restaurant(jdbc, "casa-verde");
        azulId = KitchenFixtures.restaurant(jdbc, "casa-azul");
        casaTable = KitchenFixtures.table(jdbc, casaId, "Table 7");
        azulTable = KitchenFixtures.table(jdbc, azulId, "Table 9");
        casaAdmin = token(casaId, "ADMIN");
        casaKitchen = token(casaId, "KITCHEN");
        sequence = 0;
    }

    @Test
    void onlyAdministratorsMayReadPayments() {
        casaPayment("PENDING", "TEST", DAY);

        assertThat(http.get(PAYMENTS, null).status()).isEqualTo(401);
        assertThat(http.get(PAYMENTS, "not.a.token").status()).isEqualTo(401);
        Response kitchen = http.get(PAYMENTS, casaKitchen);
        assertThat(kitchen.status()).isEqualTo(403);
        assertThat(kitchen.header("Content-Type")).contains("problem+json");
        assertThat(http.get(PAYMENTS, token(casaId, "KITCHEN", "ADMIN")).status()).isEqualTo(200);
        assertThat(http.get(PAYMENTS, casaAdmin).status()).isEqualTo(200);
    }

    @Test
    void theListIsTenantScopedNewestFirstAndMasksProviderIdentifiers() {
        UUID oldest = casaPayment("PAID", "TEST", DAY);
        UUID middle = casaPayment("PENDING", "TEST", DAY.plusSeconds(60));
        UUID newest = casaPayment("PAID", "LIVE", DAY.plusSeconds(120));
        Seeded foreign = KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", 1, "NEW", 5_000, DAY);
        KitchenFixtures.payment(jdbc, foreign, "TEST", "PAID", 5_000, DAY);

        Response response = http.get(PAYMENTS, casaAdmin);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.header("Cache-Control")).contains("no-store");
        assertThat(response.<List<String>>json("$.items[*].id")).containsExactly(newest.toString(),
                middle.toString(), oldest.toString());
        assertThat(((Number) response.json("$.totalElements")).longValue()).isEqualTo(3L);
        assertThat((String) response.json("$.items[0].provider")).isEqualTo("PAYMONGO");
        assertThat((String) response.json("$.items[0].environment")).isEqualTo("LIVE");
        assertThat((String) response.json("$.items[0].status")).isEqualTo("PAID");
        assertThat(((Number) response.json("$.items[0].amountCentavos")).longValue()).isEqualTo(31_000L);
        assertThat((String) response.json("$.items[0].currency")).isEqualTo("PHP");
        assertThat((String) response.json("$.items[0].orderId")).isNotBlank();
        assertThat((String) response.json("$.items[0].paidAt")).isNotBlank();
        assertThat((Object) response.json("$.items[1].paidAt")).isNull();
        assertThat((Object) response.json("$.items[1].providerPaymentId")).isNull();

        // Masked: the provider's prefix and last four characters only.
        assertThat((String) response.json("$.items[0].providerSessionId")).matches("^cs_\\*{4}[0-9a-f]{4}$");
        assertThat((String) response.json("$.items[0].providerPaymentId")).matches("^pay_\\*{4}[0-9a-f]{4}$");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select provider_session_id, provider_payment_id, checkout_url from payments where restaurant_id = ?",
                casaId);
        for (Map<String, Object> row : rows) {
            assertThat(response.body()).doesNotContain((String) row.get("provider_session_id"));
            assertThat(response.body()).doesNotContain(((String) row.get("checkout_url")));
            if (row.get("provider_payment_id") != null) {
                assertThat(response.body()).doesNotContain((String) row.get("provider_payment_id"));
            }
        }
        assertThat(response.body()).doesNotContainIgnoringCase("checkout").doesNotContainIgnoringCase("paymongo.com")
                .doesNotContainIgnoringCase("secret").doesNotContainIgnoringCase("payload")
                .doesNotContainIgnoringCase("credential").doesNotContainIgnoringCase("signature")
                .doesNotContain(casaId.toString()).doesNotContain("restaurantId")
                .doesNotContain("frag");
    }

    @Test
    void pagingWalksEveryPaymentOnceAndNeverCountsOtherRestaurants() {
        List<UUID> expected = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            expected.addFirst(casaPayment("PENDING", "TEST", DAY.plusSeconds(i)));
        }
        for (int i = 0; i < 12; i++) {
            Seeded foreign = KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", 100 + i, "NEW", 5_000, DAY);
            KitchenFixtures.payment(jdbc, foreign, "TEST", "PENDING", 5_000, DAY.plusSeconds(i));
        }

        List<String> seen = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            Response response = http.get(PAYMENTS + "?size=3&page=" + page, casaAdmin);
            assertThat(response.status()).isEqualTo(200);
            assertThat(((Number) response.json("$.totalElements")).longValue()).isEqualTo(7L);
            assertThat(((Number) response.json("$.totalPages")).intValue()).isEqualTo(3);
            seen.addAll(response.json("$.items[*].id"));
        }
        assertThat(seen).containsExactlyElementsOf(expected.stream().map(UUID::toString).toList());
    }

    @Test
    void paymentReadModelIncludesSafeOrderContextGroupedSummaryAndSearch() {
        UUID paid = casaPayment("PAID", "TEST", DAY);
        casaPayment("PENDING", "TEST", DAY.plusSeconds(60));
        casaPayment("FAILED", "TEST", DAY.plusSeconds(120));
        jdbc.update("update payments set payment_method = 'gcash' where id = ?", paid);

        Response response = http.get(PAYMENTS, casaAdmin);

        assertThat(response.status()).isEqualTo(200);
        assertThat((String) response.json("$.items[2].orderNumber")).isEqualTo("20260323-0001");
        assertThat((String) response.json("$.items[2].tableNumber")).isEqualTo("Table 7");
        assertThat((String) response.json("$.items[2].chairNumber")).isEqualTo("Chair 01");
        assertThat((String) response.json("$.items[2].restaurantName")).isEqualTo("Casa");
        assertThat((String) response.json("$.items[2].paymentMethod")).isEqualTo("gcash");
        assertThat((Object) response.json("$.items[1].paymentMethod")).isNull();
        assertThat(((Number) response.json("$.summary.totalCount")).longValue()).isEqualTo(3L);
        assertThat(((Number) response.json("$.summary.successfulCount")).longValue()).isEqualTo(1L);
        assertThat(((Number) response.json("$.summary.collectedCentavos")).longValue()).isEqualTo(31_000L);
        assertThat(((Number) response.json("$.summary.pendingCount")).longValue()).isEqualTo(1L);
        assertThat(((Number) response.json("$.summary.pendingCentavos")).longValue()).isEqualTo(31_000L);
        assertThat(((Number) response.json("$.summary.failedCount")).longValue()).isEqualTo(1L);

        Response successful = http.get(PAYMENTS + "?group=SUCCESSFUL", casaAdmin);
        assertThat(((Number) successful.json("$.totalElements")).longValue()).isEqualTo(1L);
        assertThat(((Number) successful.json("$.summary.totalCount")).longValue()).isEqualTo(3L);
        assertThat(ids(PAYMENTS + "?query=Table%207")).hasSize(3);
        assertThat(ids(PAYMENTS + "?query=gcash")).containsExactly(paid.toString());

        String masked = (String) response.json("$.items[2].providerPaymentId");
        assertThat(ids(PAYMENTS + "?query=" + URLEncoder.encode(masked, StandardCharsets.UTF_8)))
                .containsExactly(paid.toString());
    }

    @Test
    void statusAndDateFiltersNarrowTheListWithinTheRestaurant() {
        UUID monday = casaPayment("PENDING", "TEST", Instant.parse("2026-03-23T02:00:00Z"));
        UUID tuesdayPaid = casaPayment("PAID", "TEST", Instant.parse("2026-03-24T02:00:00Z"));
        UUID tuesdayPending = casaPayment("PENDING", "TEST", Instant.parse("2026-03-24T04:00:00Z"));
        // 17:00 UTC on the 24th is 01:00 on the 25th in Manila: the restaurant's date decides.
        UUID lateNight = casaPayment("PENDING", "TEST", Instant.parse("2026-03-24T17:00:00Z"));
        Seeded foreign = KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", 1, "NEW", 5_000, DAY);
        KitchenFixtures.payment(jdbc, foreign, "TEST", "PENDING", 5_000, Instant.parse("2026-03-24T02:00:00Z"));

        assertThat(ids(PAYMENTS + "?status=PENDING")).containsExactly(lateNight.toString(),
                tuesdayPending.toString(), monday.toString());
        assertThat(ids(PAYMENTS + "?status=PAID")).containsExactly(tuesdayPaid.toString());
        assertThat(ids(PAYMENTS + "?from=2026-03-24&to=2026-03-24")).containsExactly(tuesdayPending.toString(),
                tuesdayPaid.toString());
        assertThat(ids(PAYMENTS + "?from=2026-03-25")).containsExactly(lateNight.toString());
        assertThat(ids(PAYMENTS + "?to=2026-03-23")).containsExactly(monday.toString());
        assertThat(ids(PAYMENTS + "?status=FAILED")).isEmpty();
    }

    @Test
    void unsupportedParametersAreRejectedOrHarmless() {
        casaPayment("PENDING", "TEST", DAY);
        Seeded foreign = KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", 1, "NEW", 5_000, DAY);
        KitchenFixtures.payment(jdbc, foreign, "TEST", "PENDING", 5_000, DAY);
        for (String query : List.of(
                "?status=SETTLED", "?status=paid", "?group=SETTLED", "?status=PAID'%20OR%20'1'='1", "?from=2026-02-30", "?to=today",
                "?from=2026-03-25&to=2026-03-24", "?page=-1", "?page=x", "?size=0", "?size=101")) {
            Response response = http.get(PAYMENTS + query, casaAdmin);
            assertThat(response.status()).as(query).isEqualTo(400);
            assertThat(response.header("Content-Type")).as(query).contains("problem+json");
        }
        assertThat(http.get(PAYMENTS + "?size=100", casaAdmin).status()).isEqualTo(200);
        Response ignored = http.get(PAYMENTS + "?restaurantId=" + azulId + "&environment=LIVE", casaAdmin);
        assertThat(ignored.status()).isEqualTo(200);
        assertThat(((Number) ignored.json("$.totalElements")).longValue()).isEqualTo(1L);
    }

    private List<String> ids(String path) {
        Response response = http.get(path, casaAdmin);
        assertThat(response.status()).as(path).isEqualTo(200);
        return response.json("$.items[*].id");
    }

    private UUID casaPayment(String status, String environment, Instant createdAt) {
        Seeded order = KitchenFixtures.order(jdbc, casaId, casaTable, "Table 7", ++sequence, "NEW", 31_000, DAY);
        return KitchenFixtures.payment(jdbc, order, environment, status, 31_000, createdAt);
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }
}
