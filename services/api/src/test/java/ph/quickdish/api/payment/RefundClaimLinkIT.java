package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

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
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The claim link of the one rail that makes the diner collect the money themselves: it is stored, shown to the
 * administrator and on the order's own status page, withheld from a cook, and never written to a log.
 *
 * <p>It is the diner's own bearer capability, which is why the last of those matters as much as the first.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class RefundClaimLinkIT {

    private static final String ORDERS = "/api/staff/v1/orders";
    private static final String CLAIM_LINK = "https://transfer.example.test/claim/Zq9x7Kp2Lm4";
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
    @LocalServerPort
    private int port;

    private final HttpClient diner = HttpClient.newHttpClient();
    private StaffHttp http;
    private UUID casa;
    private UUID casaTable;
    private String admin;
    private String kitchen;
    private SeededOrder order;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        reset(gateway);
        when(gateway.provider()).thenReturn("FAKE");
        // A QR Ph refund: the provider accepts it and hands back a link the diner has three days to claim.
        doAnswer(call -> {
            CreateRefundCommand command = call.getArgument(0);
            return new ProviderRefund("ref_" + command.refundId().toString().replace("-", ""),
                    RefundStatus.PENDING, command.amountCentavos(), CLAIM_LINK);
        }).when(gateway).createRefund(any());
        http = new StaffHttp(port);
        casa = RefundItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = RefundItFixtures.table(jdbc, casa, "Table 7");
        admin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        kitchen = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("KITCHEN"));
        order = RefundItFixtures.order(jdbc, casa, casaTable, 1, PAID_AT,
                List.of(new Line("Adobo", 2, 40_000)), "NEW", "PAID", "qrph", true);
    }

    @Test
    void aClaimLinkIsStoredShownToTheAdministratorAndOnTheDinersPageAndNeverLogged(CapturedOutput output) {
        Response created = refundInFull();

        assertThat(created.status()).isEqualTo(201);
        assertThat((String) created.json("$.status")).isEqualTo("PENDING");
        assertThat((String) created.json("$.claimLink")).isEqualTo(CLAIM_LINK);

        // It is really stored, which the ledger's own constraint has to allow.
        assertThat(jdbc.queryForObject("select provider_transfer_link from order_refunds where order_id = ?",
                String.class, order.orderId())).isEqualTo(CLAIM_LINK);

        // The administrator sees it on the order.
        Response detail = http.get(ORDERS + "/" + order.orderId(), admin);
        assertThat((String) detail.json("$.refunds[0].claimLink")).isEqualTo(CLAIM_LINK);

        // The diner sees it on their own status page, with the pending amount it is worth.
        String publicOrder = publicOrder();
        assertThat(publicOrder).contains(CLAIM_LINK);
        assertThat(publicOrder).contains("\"refundPendingCentavos\":40000");
        assertThat(publicOrder).contains("\"state\":\"PENDING\"");

        // A cook sees no refund at all, so the link cannot reach them either.
        assertThat(http.get(ORDERS + "/" + order.orderId(), kitchen).body()).doesNotContain(CLAIM_LINK);

        // And it is nowhere in the service's own output: it is a bearer capability, not a diagnostic.
        assertThat(output.getAll()).doesNotContain(CLAIM_LINK);
        assertThat(output.getAll()).doesNotContain("transfer.example.test");
    }

    @Test
    void aRefundWithNoClaimLinkCarriesNullRatherThanAnEmptyString() {
        doAnswer(call -> {
            CreateRefundCommand command = call.getArgument(0);
            return new ProviderRefund("ref_" + command.refundId().toString().replace("-", ""),
                    RefundStatus.SUCCEEDED, command.amountCentavos(), null);
        }).when(gateway).createRefund(any());

        Response created = refundInFull();

        assertThat(created.status()).isEqualTo(201);
        assertThat((String) created.json("$.claimLink")).isNull();
        assertThat(publicOrder()).contains("\"claimLink\":null");
    }

    @Test
    void theDinersPageCarriesOnlyTheirOwnMoneyBesideTheLink() {
        assertThat(refundInFull().status()).isEqualTo(201);

        String publicOrder = publicOrder();

        // No refundable remainder, no refund count, no staff reason code and no provider identifier.
        assertThat(publicOrder).doesNotContain("refundableCentavos").doesNotContain("refundCount")
                .doesNotContain("providerRefundId").doesNotContain("requestedByName")
                .doesNotContain("ITEM_UNAVAILABLE");
    }

    // --------------------------------------------------------------------------------------------- helpers

    private Response refundInFull() {
        return http.post(ORDERS + "/" + order.orderId() + "/refunds", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"ITEM_UNAVAILABLE","mode":"FULL"}
                """.formatted(UUID.randomUUID(), order.version()));
    }

    /** The order as its own holder reads it, with the token the checkout handed the diner. */
    private String publicOrder() {
        try {
            HttpRequest request = HttpRequest
                    .newBuilder(URI.create("http://127.0.0.1:%d/api/public/v1/orders/%s"
                            .formatted(port, order.publicId())))
                    .header("X-Order-Token", order.token())
                    .timeout(Duration.ofSeconds(20))
                    .GET()
                    .build();
            HttpResponse<String> response = diner.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            return response.body();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
