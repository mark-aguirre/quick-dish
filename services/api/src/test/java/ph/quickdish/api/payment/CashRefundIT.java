package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * Cash back out of the drawer, which is the sensitive half of a counter sale: there is no provider to ask and no
 * trail behind it but the restaurant's own, so it is its own permission, it settles in the same transaction that
 * records it, and the reconciliation pass must never see it.
 *
 * <p>The sale each case starts from is a real one: an order entered at the counter and paid with real money
 * through the real routes, because what a refund is priced against is the frozen calculation that sale produced.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class CashRefundIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final long PRICE = 34_200;
    private static final long TENDER = 50_000;
    private static final String PASSWORD = "correct horse battery staple";

    @Autowired
    private JwtService jwt;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID product;
    private String admin;
    private String manager;
    private String cashier;
    private UUID cashierId;

    @BeforeEach
    void seedACounterThatHasTakenCash() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)",
                casa, "casa-verde-" + casa);
        product = product(category());
        admin = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("ADMIN"));
        manager = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("MANAGER"));
        cashierId = UUID.randomUUID();
        cashier = tokenFor(cashierId, "cashier@casa.test", "CASHIER");
        member("manager@casa.test", "Casa Manager", "MANAGER");
        openShift(admin);
    }

    // ------------------------------------------------------------------------------- the three refund modes

    @Test
    void afullCashRefundGivesTheWholeSaleBackAndSettlesInTheSameBreath() {
        Sale sale = cashSale();

        Response refunded = refund(admin, sale, """
                "reasonCode":"WRONG_ORDER","mode":"FULL\"""");

        assertThat(refunded.status()).as(refunded.body()).isEqualTo(201);
        Map<String, Object> refund = jdbc.queryForMap("select * from order_refunds where restaurant_id = ?", casa);
        assertThat(refund.get("provider")).isEqualTo("CASH");
        assertThat(refund.get("environment")).isEqualTo("NONE");
        assertThat(refund.get("status")).as("there is no provider to wait for, so it is settled now")
                .isEqualTo("SUCCEEDED");
        assertThat(refund.get("settled_at")).isNotNull();
        assertThat(refund.get("provider_refund_id")).isNull();
        assertThat(refund.get("lease_expires_at")).isNull();
        assertThat(((Number) refund.get("amount_centavos")).longValue()).isEqualTo(PRICE);
        assertThat(refund.get("shift_id")).as("cash out of a drawer belongs to that drawer").isNotNull();
        Map<String, Object> payment = jdbc.queryForMap("select refunded_centavos, refund_pending_centavos "
                + "from payments where restaurant_id = ?", casa);
        assertThat(((Number) payment.get("refunded_centavos")).longValue()).isEqualTo(PRICE);
        assertThat(((Number) payment.get("refund_pending_centavos")).longValue())
                .as("nothing is on its way, because it was handed over").isZero();
    }

    @Test
    void anAmountRefundTakesPartOfTheSaleAndLeavesTheRestRefundable() {
        Sale sale = cashSale();

        Response refunded = refund(admin, sale, """
                "reasonCode":"PRICE_DISPUTE","mode":"AMOUNT","amountCentavos":10000""");

        assertThat(refunded.status()).as(refunded.body()).isEqualTo(201);
        assertThat(jdbc.queryForObject("select refunded_centavos from payments where restaurant_id = ?",
                Long.class, casa)).isEqualTo(10_000L);
        Response order = http.get("/api/staff/v1/orders/" + sale.orderId(), admin);
        assertThat(order.<Integer>json("$.refundableCentavos")).isEqualTo((int) (PRICE - 10_000));
        assertThat(order.<String>json("$.refundState")).isEqualTo("PARTIALLY_REFUNDED");
    }

    @Test
    void theSmallestCashRefundTheApiTakesIsStillOnePeso() {
        Sale sale = cashSale();

        Response oneCentavo = refund(admin, sale, """
                "reasonCode":"PRICE_DISPUTE","mode":"AMOUNT","amountCentavos":1""");

        // V35 widened the database's minimum for cash -- "a peso can be handed back" -- but the request bound is
        // still the provider's hundred centavos, so the widened half is unreachable through the API. Asserted as
        // it behaves today: whether the request bound should follow the database is a product decision, and the
        // difference costs nothing until a restaurant needs to hand back less than a peso.
        assertThat(oneCentavo.status()).isEqualTo(400);
        assertThat(oneCentavo.<String>json("$.detail")).contains("amountCentavos");
        assertThat(refund(admin, sale, """
                "reasonCode":"PRICE_DISPUTE","mode":"AMOUNT","amountCentavos":100""").status())
                .as("one peso is the smallest the API takes, and cash takes it").isEqualTo(201);
        assertThat(jdbc.queryForObject("select refunded_centavos from payments where restaurant_id = ?",
                Long.class, casa)).isEqualTo(100L);
    }

    @Test
    void aLineRefundTakesTheUnitsOffTheKitchenTicketAndCreditsTheirShareOfTheSale() {
        Sale sale = cashSale(2);

        Response refunded = refund(admin, sale, """
                "reasonCode":"ITEM_UNAVAILABLE","mode":"LINES","lines":[{"orderItemId":"%s","quantity":1}]"""
                .formatted(sale.lineId()));

        assertThat(refunded.status()).as(refunded.body()).isEqualTo(201);
        assertThat(jdbc.queryForObject("select sum(quantity) from order_refund_lines where restaurant_id = ?",
                Integer.class, casa)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select refunded_centavos from payments where restaurant_id = ?",
                Long.class, casa)).isEqualTo(PRICE);
        Response board = http.get("/api/staff/v1/kitchen/orders", admin);
        assertThat(board.<List<Integer>>json("$..items[*].cancelledQuantity"))
                .as("the kitchen has to know which unit not to make").contains(1);
    }

    @Test
    void theCreditNoteIsOnTheReceiptWithItsReasonAndNoStaffSentence() {
        Sale sale = cashSale();
        refund(admin, sale, """
                "reasonCode":"ITEM_UNAVAILABLE","mode":"AMOUNT","amountCentavos":10000,
                 "note":"Told the cook to bin it.\"""");

        Response receipt = http.get("/api/staff/v1/orders/" + sale.orderId() + "/receipt", admin);

        assertThat(receipt.status()).as(receipt.body()).isEqualTo(200);
        assertThat(receipt.<List<Object>>json("$.receipt.creditNotes")).hasSize(1);
        assertThat(receipt.<String>json("$.receipt.creditNotes[0].creditNoteNumber")).contains("-CN");
        assertThat(receipt.<String>json("$.receipt.creditNotes[0].reasonCode")).isEqualTo("ITEM_UNAVAILABLE");
        assertThat(receipt.body()).as("a note is written for colleagues and never printed for a diner")
                .doesNotContain("Told the cook to bin it.");
    }

    // ------------------------------------------------------------------ who may give cash back, and under what

    @Test
    void aCashierNeedsAManagerStandingThereAndTheGrantIsSpentOnTheRefund() {
        Sale sale = cashSale();

        Response unprompted = refund(cashier, sale, """
                "reasonCode":"WRONG_ORDER","mode":"FULL\"""");
        assertThat(unprompted.status()).isEqualTo(403);
        assertThat(unprompted.<String>json("$.type")).isEqualTo("urn:quickdish:problem:override-required");
        assertThat(count("select count(*) from order_refunds where restaurant_id = ?")).isZero();

        String token = http.post("/api/staff/v1/overrides", cashier, """
                {"permission":"PAYMENT_CASH_VOID","managerEmail":"manager@casa.test",
                 "managerPassword":"%s","clientRequestId":"%s"}""".formatted(PASSWORD, UUID.randomUUID()))
                .json("$.token");

        Response approved = refund(cashier, sale, """
                "reasonCode":"WRONG_ORDER","mode":"FULL","managerOverrideToken":"%s\"""".formatted(token));

        assertThat(approved.status()).as(approved.body()).isEqualTo(201);
        assertThat(jdbc.queryForObject("select count(*) from staff_override_grants where restaurant_id = ? "
                        + "and consumed_at is not null", Integer.class, casa))
                .as("the grant is single use and this refund spent it").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from audit_events where restaurant_id = ? "
                        + "and event = 'MANAGER_OVERRIDE_USED'", Integer.class, casa)).isEqualTo(1);
    }

    @Test
    void aGrantForTheProviderRefundDoesNotAuthoriseGivingCashBack() {
        Sale sale = cashSale();
        String wrongAct = http.post("/api/staff/v1/overrides", cashier, """
                {"permission":"ORDER_REFUND","managerEmail":"manager@casa.test",
                 "managerPassword":"%s","clientRequestId":"%s"}""".formatted(PASSWORD, UUID.randomUUID()))
                .json("$.token");

        Response refused = refund(cashier, sale, """
                "reasonCode":"WRONG_ORDER","mode":"FULL","managerOverrideToken":"%s\"""".formatted(wrongAct));

        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.<String>json("$.type")).isEqualTo("urn:quickdish:problem:override-invalid");
        assertThat(count("select count(*) from order_refunds where restaurant_id = ?")).isZero();
    }

    @Test
    void aManagerGivesCashBackWithNobodysApprovalBecauseTheyHoldTheActThemselves() {
        Sale sale = cashSale();

        Response refunded = refund(manager, sale, """
                "reasonCode":"WRONG_ORDER","mode":"FULL\"""");

        assertThat(refunded.status()).as(refunded.body()).isEqualTo(201);
        assertThat(count("select count(*) from staff_override_grants where restaurant_id = ?")).isZero();
    }

    @Test
    void everyCashRefundIsRecordedAsTheMovementOfPhysicalCashItIs() {
        Sale sale = cashSale();

        refund(admin, sale, """
                "reasonCode":"WRONG_ORDER","mode":"FULL\"""");

        Map<String, Object> event = jdbc.queryForMap("select * from audit_events where restaurant_id = ? "
                + "and event = 'ORDER_REFUNDED'", casa);
        assertThat(event.get("category")).isEqualTo("MONEY");
        assertThat(String.valueOf(event.get("details"))).contains("WRONG_ORDER").contains("34200");
        assertThat(jdbc.queryForObject("select count(*) from order_staff_actions where restaurant_id = ?",
                Integer.class, casa)).as("and in the order's own trail beside it").isEqualTo(1);
    }

    // --------------------------------------------------------------------- what the money side must not do

    @Test
    void theReconciliationPassNeverSeesACashRefundBecauseThereIsNothingToReconcile() {
        Sale sale = cashSale();
        refund(admin, sale, """
                "reasonCode":"WRONG_ORDER","mode":"FULL\"""");

        // The unsettled index is partial on the waiting states, so a settled cash row is not in it at all.
        assertThat(jdbc.queryForObject("select count(*) from order_refunds where restaurant_id = ? "
                        + "and status in ('REQUESTED', 'PENDING')", Integer.class, casa)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from order_refunds where restaurant_id = ? "
                        + "and provider = 'CASH' and (provider_refund_id is not null "
                        + "or provider_transfer_link is not null)", Integer.class, casa)).isZero();
    }

    @Test
    void moreCashThanTheDrawerTookForThisSaleIsNeverGivenBack() {
        Sale sale = cashSale();

        Response tooMuch = refund(admin, sale, """
                "reasonCode":"PRICE_DISPUTE","mode":"AMOUNT","amountCentavos":%d""".formatted(PRICE + 1));

        assertThat(tooMuch.status()).isEqualTo(409);
        assertThat(count("select count(*) from order_refunds where restaurant_id = ?")).isZero();
        assertThat(jdbc.queryForObject("select refunded_centavos from payments where restaurant_id = ?",
                Long.class, casa)).isZero();
    }

    @Test
    void aCashSaleIsNeverReportedAsUnrefundableForWantOfAProviderReference() {
        Sale sale = cashSale();

        Response order = http.get("/api/staff/v1/orders/" + sale.orderId(), admin);

        // A counter payment reaches no provider, so it carries no provider payment id and the database forbids it
        // one. Reading that absence as "the provider sent no reference" is what told every console that every
        // cash sale was unrefundable, and disabled the one button a cashier needs to hand money back.
        // The field is omitted rather than sent null, so its absence is the answer.
        assertThat(order.body()).doesNotContain("refundsUnavailable");
        assertThat(order.<Integer>json("$.refundableCentavos")).isEqualTo((int) PRICE);
        assertThat(http.get("/api/staff/v1/orders", admin).body())
                .as("and the list says the same as the detail").doesNotContain("refundsUnavailable");
    }

    @Test
    void theDetailNamesTheRailTheMoneyCameInOnSoTheConsoleKnowsWhichApprovalToAskFor() {
        Sale sale = cashSale();

        Response order = http.get("/api/staff/v1/orders/" + sale.orderId(), admin);

        // Giving cash back is PAYMENT_CASH_VOID and reversing a provider charge is ORDER_REFUND. The console has
        // no other way to tell the two sales apart, and a grant minted for the wrong act is refused, which left a
        // cashier with a manager beside them and no way through.
        assertThat((String) order.json("$.paymentMethod")).isEqualTo("CASH");
    }

    @Test
    void theChangeTheCustomerWalkedAwayWithIsNotPartOfWhatCanBeRefunded() {
        Sale sale = cashSale();

        // PHP 500 was handed over for a PHP 342 sale; PHP 158 went straight back. Only the sale is refundable.
        Response order = http.get("/api/staff/v1/orders/" + sale.orderId(), admin);

        assertThat(order.<Integer>json("$.refundableCentavos")).isEqualTo((int) PRICE);
        assertThat(refund(admin, sale, """
                "reasonCode":"PRICE_DISPUTE","mode":"AMOUNT","amountCentavos":%d""".formatted(TENDER)).status())
                .isEqualTo(409);
    }

    // ------------------------------------------------------------------------------------------- helpers

    /** One counter sale, paid with cash: the order, its single line, and the version a refund quotes. */
    private record Sale(String orderId, String lineId, long version) {
    }

    private Sale cashSale() {
        return cashSale(1);
    }

    private Sale cashSale(int quantity) {
        Response created = http.post("/api/staff/v1/orders", admin, """
                {"clientRequestId":"%s","channel":"TAKEOUT","items":[{"productId":"%s","quantity":%d}]}"""
                .formatted(UUID.randomUUID(), product, quantity));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        String orderId = created.json("$.orderId");
        long due = ((Number) created.<Object>json("$.amountDueCentavos")).longValue();
        Response tender = http.post("/api/staff/v1/orders/" + orderId + "/cash-payment", admin, """
                {"clientRequestId":"%s","tenderedCentavos":%d,"expectedAmountDueCentavos":%d}"""
                .formatted(UUID.randomUUID(), Math.max(TENDER, due), due));
        assertThat(tender.status()).as(tender.body()).isEqualTo(201);
        Response order = http.get("/api/staff/v1/orders/" + orderId, admin);
        return new Sale(orderId, order.json("$.items[0].orderItemId"),
                ((Number) order.<Object>json("$.version")).longValue());
    }

    private Response refund(String token, Sale sale, String fields) {
        return http.post("/api/staff/v1/orders/" + sale.orderId() + "/refunds", token, """
                {"clientRequestId":"%s","expectedVersion":%d,%s}"""
                .formatted(UUID.randomUUID(), sale.version(), fields));
    }

    private void openShift(String token) {
        Response opened = http.post("/api/staff/v1/shifts", token, """
                {"clientRequestId":"%s","openingFloatCentavos":200000}""".formatted(UUID.randomUUID()));
        assertThat(opened.status()).as(opened.body()).isEqualTo(201);
    }

    private UUID category() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", id, casa);
        return id;
    }

    private UUID product(UUID categoryId) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                + "display_position, available) values (?, ?, ?, 'Pancit Canton', ?, 0, true)",
                id, casa, categoryId, PRICE);
        return id;
    }

    private void member(String email, String displayName, String... roles) {
        jdbc.update("""
                insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status)
                values (?, ?, ?, ?, ?, ?::text[], 'ACTIVE')
                """, UUID.randomUUID(), casa, email, displayName, passwordEncoder.encode(PASSWORD),
                "{" + String.join(",", roles) + "}");
    }

    private String tokenFor(UUID id, String email, String... roles) {
        jdbc.update("""
                insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status)
                values (?, ?, ?, 'Casa Staff', ?, ?::text[], 'ACTIVE')
                """, id, casa, email, passwordEncoder.encode(PASSWORD), "{" + String.join(",", roles) + "}");
        return jwt.issue(id, new TenantId(casa), List.of(roles)).value();
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class, casa);
    }
}
