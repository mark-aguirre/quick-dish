package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.payment.RefundItFixtures.Line;
import ph.quickdish.api.payment.RefundItFixtures.SeededOrder;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The claim link one payment rail returns instead of moving the money itself (D42): it is stored with the refund,
 * shown to an {@code ADMIN} and to the diner who holds the order's own token, withheld from a {@code KITCHEN}
 * caller, and never written to a log, because it is a bearer capability — whoever holds it collects the money.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class RefundClaimLinkIT {

    private static final String ORDERS = "/api/staff/v1/orders";
    private static final String PUBLIC_ORDERS = "/api/public/v1/orders/";
    /** An hour ago, so every method's refund window is open and the test does not rot with the calendar. */
    private static final Instant PAID_AT = Instant.now().minus(Duration.ofHours(1));

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @DynamicPropertySource
    static void fakeGatewayWithClaimLinks(DynamicPropertyRegistry registry) {
        registry.add("quickdish.payment.gateway", () -> "fake");
        registry.add("quickdish.payment.fake.checkout-base-url", () -> "http://localhost:4173/fake-checkout");
        registry.add("quickdish.payment.fake.refund-claim-link", () -> "true");
        // The rail that returns a link leaves the refund waiting until the diner claims it, which is also the
        // only state the diner's own status page shows a link in.
        registry.add("quickdish.payment.fake.refund-outcome", () -> "pending");
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private StaffHttp http;
    private UUID casa;
    private String admin;
    private String kitchen;
    private SeededOrder order;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = RefundItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        UUID casaTable = RefundItFixtures.table(jdbc, casa, "Table 7");
        admin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        kitchen = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("KITCHEN"));
        order = RefundItFixtures.paidOrder(jdbc, casa, casaTable, 1, PAID_AT,
                List.of(new Line("Chicken adobo", 2, 40_000), new Line("Soft drink", 1, 5_000)));
    }

    @Test
    void aClaimLinkIsStoredShownToItsAdminAndItsDinerAndNeverLogged(CapturedOutput output) {
        Response refund = http.post(ORDERS + "/" + order.orderId() + "/refunds", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), order.version()));

        assertThat(refund.status()).as(refund.body()).isEqualTo(201);
        assertThat((String) refund.json("$.status")).isEqualTo("PENDING");
        String claimLink = refund.json("$.claimLink");
        assertThat(claimLink).startsWith("https://");

        // Stored with the refund, which is the only row allowed to hold one.
        assertThat(jdbc.queryForObject("select provider_transfer_link from order_refunds where order_id = ?",
                String.class, order.orderId())).isEqualTo(claimLink);

        // The admin's own order detail carries it, beside the masked provider id.
        Response detail = http.get(ORDERS + "/" + order.orderId(), admin);
        assertThat(detail.status()).isEqualTo(200);
        assertThat((String) detail.json("$.refunds[0].claimLink")).isEqualTo(claimLink);
        assertThat((String) detail.json("$.refunds[0].providerRefundId")).contains("****");

        // The diner's own status page carries it: it is their money to collect.
        Response status = publicStatus(order.token());
        assertThat(status.status()).isEqualTo(200);
        assertThat((String) status.json("$.refund.claimLink")).isEqualTo(claimLink);

        // The kitchen screen has no business with the money at all.
        Response kitchenDetail = http.get(ORDERS + "/" + order.orderId(), kitchen);
        assertThat(kitchenDetail.status()).isEqualTo(200);
        assertThat(kitchenDetail.body()).doesNotContain(claimLink);
        assertThat(kitchenDetail.<List<Object>>json("$.refunds")).isEmpty();

        // Nothing wrote it anywhere a log reader could find it.
        assertThat(output.getAll()).doesNotContain(claimLink)
                .doesNotContain(FakePaymentGateway.CLAIM_LINK_BASE);
    }

    @Test
    void aStatusPageOfAnotherOrdersTokenCarriesNoClaimLink() {
        assertThat(http.post(ORDERS + "/" + order.orderId() + "/refunds", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), order.version())).status()).isEqualTo(201);

        Response wrongToken = publicStatus("x".repeat(43));

        assertThat(wrongToken.status()).isEqualTo(404);
        assertThat(wrongToken.body()).doesNotContain("claimLink");
    }

    private Response publicStatus(String token) {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:%d%s%s".formatted(port, PUBLIC_ORDERS, order.publicId())))
                .timeout(Duration.ofSeconds(30))
                .header("X-Order-Token", token)
                .GET()
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body(), response.headers());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
