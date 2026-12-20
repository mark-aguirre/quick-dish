package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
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
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * Who may see and do what with an order's money. A {@code KITCHEN} token is refused on both write routes and
 * receives none of the refund money on either read route — asserted as the JSON key being <em>missing</em>, not as
 * a null, which is why §5.3 keeps those fields out of {@code required}. An administrator of another restaurant
 * gets the same {@code 404} as an unknown id.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class StaffOrderRefundAccessIT {

    private static final String ORDERS = "/api/staff/v1/orders";
    private static final Instant PAID_AT = Instant.now().minus(Duration.ofHours(1));

    /** Every money field §5.3 keeps from a cook. */
    private static final List<String> MONEY_FIELDS = List.of("refundState", "refundedCentavos",
            "refundableCentavos", "refundPendingCentavos", "refundsUnavailable", "lastAction", "paymentMethod");

    /** Every field a cook does receive, because the ticket needs them. */
    private static final List<String> FULFILMENT_FIELDS = List.of("cancelledAt", "cancelledQuantity",
            "orderItemId", "refundableQuantity");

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

    private StaffHttp http;
    private UUID casa;
    private UUID azul;
    private UUID casaTable;
    private String casaAdmin;
    private String casaKitchen;
    private String azulAdmin;
    private SeededOrder order;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        reset(gateway);
        when(gateway.provider()).thenReturn("FAKE");
        doAnswer(call -> {
            CreateRefundCommand command = call.getArgument(0);
            return new ProviderRefund("ref_" + command.refundId().toString().replace("-", ""),
                    RefundStatus.SUCCEEDED, command.amountCentavos(), null);
        }).when(gateway).createRefund(any());
        http = new StaffHttp(port);
        casa = RefundItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        azul = RefundItFixtures.restaurant(jdbc, "casa-azul-" + UUID.randomUUID());
        casaTable = RefundItFixtures.table(jdbc, casa, "Table 7");
        casaAdmin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        casaKitchen = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("KITCHEN"));
        azulAdmin = StaffTestTokens.issueFor(jwtService, jdbc, azul, List.of("ADMIN"));
        order = RefundItFixtures.paidOrder(jdbc, casa, casaTable, 1, PAID_AT,
                List.of(new Line("Adobo", 2, 40_000), new Line("Soft drink", 1, 5_000)));
    }

    // ------------------------------------------------------------------------------------- the write routes

    @Test
    void aKitchenTokenIsRefusedOnBothWriteRoutesWithoutAnythingBeingWritten() {
        Response cancel = http.post(ORDERS + "/" + order.orderId() + "/cancel", casaKitchen, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"KITCHEN_ERROR"}
                """.formatted(UUID.randomUUID(), order.version()));
        Response refund = http.post(ORDERS + "/" + order.orderId() + "/refunds", casaKitchen, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), order.version()));

        assertThat(cancel.status()).isEqualTo(403);
        assertThat(refund.status()).isEqualTo(403);
        assertThat(statusOf()).isEqualTo("NEW");
        assertThat(actionCount()).isZero();
        assertThat(refundCount()).isZero();
        verify(gateway, never()).createRefund(any());
    }

    @Test
    void anAdministratorOfAnotherRestaurantGetsTheSameAnswerAsAnUnknownId() {
        Response stranger = http.post(ORDERS + "/" + order.orderId() + "/refunds", azulAdmin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), order.version()));
        Response unknown = http.post(ORDERS + "/" + UUID.randomUUID() + "/refunds", azulAdmin, """
                {"clientRequestId":"%s","expectedVersion":0,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID()));

        assertThat(stranger.status()).isEqualTo(404);
        assertThat(unknown.status()).isEqualTo(404);
        // The same problem, so one restaurant cannot tell another's order from an id that never existed. Only the
        // echoed path and the request id differ, and neither says anything about the order.
        assertThat((String) stranger.json("$.type")).isEqualTo(unknown.json("$.type"));
        assertThat((String) stranger.json("$.detail")).isEqualTo(unknown.json("$.detail"));
        assertThat((String) stranger.json("$.title")).isEqualTo(unknown.json("$.title"));
        assertThat(stranger.body()).doesNotContain(order.orderNumber());
        assertThat(refundCount()).isZero();
    }

    @Test
    void anUnauthenticatedCallerIsRefusedBeforeAnyRoleIsConsulted() {
        Response response = http.post(ORDERS + "/" + order.orderId() + "/refunds", null, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), order.version()));

        assertThat(response.status()).isEqualTo(401);
        assertThat(refundCount()).isZero();
    }

    // -------------------------------------------------------------------------------------- the read routes

    @Test
    void aKitchenCallerReceivesNoRefundMoneyOnTheOrderDetailFieldByField() {
        refundOneLine();

        Response response = http.get(ORDERS + "/" + order.orderId(), casaKitchen);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.<List<Object>>json("$.refunds")).isEmpty();
        for (String field : MONEY_FIELDS) {
            assertThat(response.body()).as("%s is absent, not null", field)
                    .doesNotContain("\"" + field + "\"");
        }
        for (String field : FULFILMENT_FIELDS) {
            assertThat(response.body()).as("%s is present", field).contains("\"" + field + "\"");
        }
        assertThat(((Number) response.json("$.items[0].cancelledQuantity")).intValue()).isEqualTo(1);
        assertThat(((Number) response.json("$.items[0].refundableQuantity")).intValue()).isEqualTo(1);
        assertThat((String) response.json("$.items[0].orderItemId")).isEqualTo(order.line(0).toString());
    }

    @Test
    void aKitchenCallerReceivesNoRefundMoneyOnTheOrderListEither() {
        refundOneLine();

        Response response = http.get(ORDERS, casaKitchen);

        assertThat(response.status()).isEqualTo(200);
        for (String field : MONEY_FIELDS) {
            assertThat(response.body()).as("%s is absent from the list too", field)
                    .doesNotContain("\"" + field + "\"");
        }
        assertThat(response.body()).contains("\"cancelledAt\"");
    }

    @Test
    void anAdministratorReceivesEveryRefundFieldOnBothReadRoutes() {
        refundOneLine();

        Response detail = http.get(ORDERS + "/" + order.orderId(), casaAdmin);
        Response list = http.get(ORDERS, casaAdmin);

        assertThat(detail.status()).isEqualTo(200);
        assertThat(detail.<List<Object>>json("$.refunds")).hasSize(1);
        assertThat(((Number) detail.json("$.refundedCentavos")).longValue()).isEqualTo(20_000);
        assertThat(((Number) detail.json("$.refundableCentavos")).longValue()).isEqualTo(25_000);
        assertThat(((Number) detail.json("$.refundPendingCentavos")).longValue()).isZero();
        assertThat((String) detail.json("$.refundState")).isEqualTo("PARTIALLY_REFUNDED");
        assertThat((String) detail.json("$.lastAction.action")).isEqualTo("REFUND_LINES");
        assertThat((String) detail.json("$.lastAction.actorName")).isNotBlank();
        assertThat((String) detail.json("$.paymentMethod"))
                .as("the rail this sale's money came in on, which decides the act a refund of it is")
                .isEqualTo("PROVIDER");
        assertThat((String) list.json("$.items[0].refundState")).isEqualTo("PARTIALLY_REFUNDED");
        assertThat(((Number) list.json("$.items[0].refundedCentavos")).longValue()).isEqualTo(20_000);
    }

    @Test
    void theProvidersRefundIdentifierIsMaskedForTheAdministratorAndAbsentForTheCook() {
        refundOneLine();
        String providerRefundId = jdbc.queryForObject(
                "select provider_refund_id from order_refunds where order_id = ?", String.class, order.orderId());

        Response detail = http.get(ORDERS + "/" + order.orderId(), casaAdmin);

        assertThat(providerRefundId).startsWith("ref_");
        assertThat((String) detail.json("$.refunds[0].providerRefundId"))
                .matches("ref_\\*+[A-Za-z0-9]{4}")
                .isNotEqualTo(providerRefundId)
                .endsWith(providerRefundId.substring(providerRefundId.length() - 4));
        assertThat(detail.body()).doesNotContain(providerRefundId);
        assertThat(http.get(ORDERS + "/" + order.orderId(), casaKitchen).body())
                .doesNotContain(providerRefundId);
    }

    @Test
    void anOrderWithNoPaymentReportsNothingRefundableRatherThanItsTotal() {
        SeededOrder unpaid = RefundItFixtures.order(jdbc, casa, casaTable, 2, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)), "AWAITING_PAYMENT", "PENDING", null, false);

        Response response = http.get(ORDERS + "/" + unpaid.orderId(), casaAdmin);

        assertThat(((Number) response.json("$.refundableCentavos")).longValue()).isZero();
        assertThat((String) response.json("$.refundState")).isEqualTo("NONE");
        assertThat(response.<List<Object>>json("$.refunds")).isEmpty();
    }

    @Test
    void theThreeEnforcementLayersEachRefuseOnTheirOwn() {
        // The matcher: the route is under the staff API, which an operator key cannot reach at all.
        Response operator = http.post(ORDERS + "/" + order.orderId() + "/refunds", null, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), order.version()));
        assertThat(operator.status()).isEqualTo(401);

        // The controller: a KITCHEN token authenticates but may not act.
        assertThat(http.post(ORDERS + "/" + order.orderId() + "/refunds", casaKitchen, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), order.version())).status()).isEqualTo(403);

        // The service: its own @PreAuthorize carries the same rule, which a controller change cannot widen. It
        // names the permission rather than a role, and admits the override authority so the service itself can
        // answer override-required instead of the filter chain refusing the attempt first.
        assertThat(Stream.of(RefundService.class.getDeclaredMethods())
                .filter(method -> method.getName().equals("createRefund"))
                .map(method -> method.getAnnotation(PreAuthorize.class))
                .filter(Objects::nonNull)
                .map(PreAuthorize::value)
                .toList())
                .singleElement(InstanceOfAssertFactories.STRING)
                .contains("PERM_ORDER_REFUND")
                .contains("PERM_ORDER_REFUND_VIA_OVERRIDE")
                .doesNotContain("hasRole");
    }

    // --------------------------------------------------------------------------------------------- helpers

    private void refundOneLine() {
        Response response = http.post(ORDERS + "/" + order.orderId() + "/refunds", casaAdmin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"ITEM_UNAVAILABLE","mode":"LINES",
                 "lines":[{"orderItemId":"%s","quantity":1}]}
                """.formatted(UUID.randomUUID(), order.version(), order.line(0)));
        assertThat(response.status()).isEqualTo(201);
    }

    private String statusOf() {
        return jdbc.queryForObject("select status from orders where id = ?", String.class, order.orderId());
    }

    private int actionCount() {
        return jdbc.queryForObject("select count(*) from order_staff_actions where order_id = ?", Integer.class,
                order.orderId());
    }

    private int refundCount() {
        return jdbc.queryForObject("select count(*) from order_refunds where order_id = ?", Integer.class,
                order.orderId());
    }
}
