package ph.quickdish.api.shift;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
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
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * A counter sale from the drawer being opened to the day being closed, over real HTTP, because the arithmetic that
 * matters here spans five features and no unit can see it: the tender's change, what the drawer is then expected to
 * hold, what the Z-read says the restaurant sold, and whether that agrees with the payments the same window
 * recorded and with {@code /reports/sales} over the same instants.
 *
 * <p>Nothing here states an amount the server could compute. The cashier sends a tender and the amount the screen
 * showed; every other figure is read back and reconciled against the rows behind it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class CounterSaleAndDayCloseIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final ZoneId MANILA = ZoneId.of("Asia/Manila");
    /** PHP 342.00, the sale the whole file is about, and PHP 500.00 handed over for it. */
    private static final long PRICE = 34_200;
    private static final long TENDER = 50_000;
    private static final long FLOAT = 200_000;

    @Autowired
    private JwtService jwt;
    @Autowired
    private JdbcTemplate jdbc;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID azul;
    private UUID product;
    private String cashier;
    private String manager;
    private String admin;
    private String azulAdmin;

    @BeforeEach
    void seedOneRestaurantWithOneDishAndOneOfEachRole() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = restaurant("casa-verde");
        azul = restaurant("casa-azul");
        product = product(casa, category(casa), PRICE);
        cashier = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("CASHIER"));
        manager = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("MANAGER"));
        admin = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("ADMIN"));
        azulAdmin = StaffTestTokens.issueFor(jwt, jdbc, azul, List.of("ADMIN"));
    }

    // ------------------------------------------------------------------------------ the tender and its change

    @Test
    void aTakeoutSaleTakesTheCashGivesTheChangeAndPutsTheTicketOnTheBoard() {
        openShift(cashier);
        String orderId = enterTakeoutOrder(cashier);

        Response tender = tender(cashier, orderId, UUID.randomUUID(), TENDER, PRICE);

        assertThat(tender.status()).as(tender.body()).isEqualTo(201);
        assertThat(tender.<Integer>json("$.amountDueCentavos")).isEqualTo((int) PRICE);
        assertThat(tender.<Integer>json("$.tenderedCentavos")).isEqualTo((int) TENDER);
        assertThat(tender.<Integer>json("$.changeCentavos")).as("PHP 500 for a PHP 342 sale is PHP 158 back")
                .isEqualTo((int) (TENDER - PRICE));
        assertThat(tender.<String>json("$.subjectKind")).isEqualTo("ORDER");
        assertThat(tender.<String>json("$.subjectStatus")).as("a paid order is on the kitchen board")
                .isEqualTo("NEW");
        assertThat(tender.<Boolean>json("$.receiptAvailable")).isTrue();
        assertThat(tender.body()).as("a cash payment has no provider identity to leak")
                .doesNotContain("provider").doesNotContain("cs_");

        Map<String, Object> payment = jdbc.queryForMap("select * from payments where restaurant_id = ?", casa);
        assertThat(payment.get("provider")).isEqualTo("CASH");
        assertThat(payment.get("environment")).isEqualTo("NONE");
        assertThat(payment.get("payment_method")).isEqualTo("cash");
        assertThat(payment.get("status")).isEqualTo("PAID");
        assertThat(payment.get("paid_at")).as("money that arrived always records when").isNotNull();
        assertThat(payment.get("tendered_centavos")).isEqualTo(TENDER);
        assertThat(payment.get("change_centavos")).isEqualTo(TENDER - PRICE);
        assertThat(payment.get("shift_id")).as("cash nobody counted is the gap the drawer closes").isNotNull();
        assertThat(payment.get("collected_by")).isNotNull();
        assertThat(jdbc.queryForObject("select channel from orders where id = ?::uuid", String.class, orderId))
                .isEqualTo("TAKEOUT");
    }

    @Test
    void aDoubleTappedConfirmReplaysTheTenderInsteadOfTakingTheMoneyTwice() {
        openShift(cashier);
        String orderId = enterTakeoutOrder(cashier);
        UUID key = UUID.randomUUID();
        Response first = tender(cashier, orderId, key, TENDER, PRICE);

        Response replay = tender(cashier, orderId, key, TENDER, PRICE);

        assertThat(first.status()).isEqualTo(201);
        assertThat(replay.status()).as("the same key answers with the money it already took").isEqualTo(200);
        assertThat(replay.<String>json("$.paymentId")).isEqualTo(first.json("$.paymentId"));
        assertThat(replay.<Integer>json("$.changeCentavos")).isEqualTo(first.json("$.changeCentavos"));
        assertThat(count("select count(*) from payments where restaurant_id = ?", casa)).isEqualTo(1);
    }

    @Test
    void aTenderBelowTheSaleAndAnAmountThatMovedBothTakeNothing() {
        openShift(cashier);
        String orderId = enterTakeoutOrder(cashier);

        Response short_ = tender(cashier, orderId, UUID.randomUUID(), PRICE - 1, PRICE);
        Response stale = tender(cashier, orderId, UUID.randomUUID(), TENDER, PRICE - 100);

        assertThat(short_.status()).isEqualTo(400);
        assertThat(short_.<String>json("$.type")).isEqualTo("urn:quickdish:problem:cash-tender-invalid");
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.<String>json("$.type")).isEqualTo("urn:quickdish:problem:cash-amount-changed");
        assertThat(count("select count(*) from payments where restaurant_id = ?", casa))
                .as("a refused tender records nothing").isZero();
    }

    @Test
    void noCashIsTakenWithNoDrawerOpenAtAll() {
        String orderId = enterTakeoutOrder(cashier);

        Response refused = tender(cashier, orderId, UUID.randomUUID(), TENDER, PRICE);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.<String>json("$.type")).isEqualTo("urn:quickdish:problem:shift-not-open");
        assertThat(count("select count(*) from payments where restaurant_id = ?", casa)).isZero();
    }

    // -------------------------------------------------------------------------- the drawer and the two reads

    @Test
    void theExpectedDrawerIsTheFloatPlusTheCashTakenAndTheCountIsMeasuredAgainstIt() {
        String shiftId = openShift(cashier);
        tender(cashier, enterTakeoutOrder(cashier), UUID.randomUUID(), TENDER, PRICE);

        Response xRead = http.post("/api/staff/v1/shifts/" + shiftId + "/x-reads", cashier, null);

        assertThat(xRead.status()).as(xRead.body()).isEqualTo(201);
        assertThat(xRead.<String>json("$.kind")).isEqualTo("X");
        assertThat(xRead.<Integer>json("$.drawer.openingFloatCentavos")).isEqualTo((int) FLOAT);
        assertThat(xRead.<Integer>json("$.drawer.cashSalesCentavos")).isEqualTo((int) PRICE);
        assertThat(xRead.<Integer>json("$.drawer.cashSaleCount")).isEqualTo(1);
        assertThat(xRead.<Integer>json("$.drawer.expectedCentavos"))
                .as("the change went back to the customer, so only the sale is in the drawer")
                .isEqualTo((int) (FLOAT + PRICE));
        assertThat(xRead.<Object>json("$.drawer.countedCentavos")).as("an open drawer has not been counted")
                .isNull();
        assertThat(xRead.<Integer>json("$.tenders.cashCentavos")).isEqualTo((int) PRICE);
        assertThat(xRead.<Integer>json("$.tenders.providerCentavos")).isZero();
        assertThat(xRead.<Integer>json("$.channels.takeoutCentavos")).isEqualTo((int) PRICE);

        Response repeated = http.post("/api/staff/v1/shifts/" + shiftId + "/x-reads", cashier, null);
        assertThat(repeated.<Integer>json("$.drawer.expectedCentavos"))
                .as("an X-read changes nothing, so two of them agree").isEqualTo((int) (FLOAT + PRICE));
    }

    @Test
    void aDrawerCountedFiftyPesosShortIsRecordedAsAVarianceAManagerThenApproves() {
        String shiftId = openShift(cashier);
        tender(cashier, enterTakeoutOrder(cashier), UUID.randomUUID(), TENDER, PRICE);
        long counted = FLOAT + PRICE - 5_000;

        Response closed = close(cashier, shiftId, counted);

        assertThat(closed.status()).as(closed.body()).isEqualTo(200);
        assertThat(closed.<Integer>json("$.countedCentavos")).isEqualTo((int) counted);
        assertThat(closed.<Integer>json("$.expectedCentavos")).isEqualTo((int) (FLOAT + PRICE));
        assertThat(closed.<Integer>json("$.varianceCentavos")).as("short is negative").isEqualTo(-5_000);
        assertThat(closed.<Boolean>json("$.withinTolerance")).isFalse();
        assertThat(closed.<Boolean>json("$.varianceApproved")).isFalse();

        Response approved = http.post("/api/staff/v1/shifts/" + shiftId + "/variance-approval", manager,
                """
                {"clientRequestId":"%s","note":"Counted twice, PHP 50 short."}""".formatted(UUID.randomUUID()));

        assertThat(approved.status()).as(approved.body()).isEqualTo(200);
        assertThat(approved.<Boolean>json("$.varianceApproved")).isTrue();
        assertThat(approved.<String>json("$.varianceApprovedBy.id")).isNotNull();
        // A cashier counts a drawer; a manager accepts what the count says. The matrix is asserted route by route
        // in StaffPermissionMatrixIT; what matters here is that the approval really is a second person's act.
        assertThat(approved.<String>json("$.varianceApprovedBy.id"))
                .isNotEqualTo(closed.<String>json("$.closedBy.id"));
    }

    @Test
    void aSecondShiftIsRefusedWhileOneIsStillOpen() {
        openShift(cashier);

        Response second = http.post("/api/staff/v1/shifts", cashier,
                """
                {"clientRequestId":"%s","openingFloatCentavos":%d}""".formatted(UUID.randomUUID(), FLOAT));

        assertThat(second.status()).isEqualTo(409);
        assertThat(second.<String>json("$.type")).isEqualTo("urn:quickdish:problem:shift-already-open");
        assertThat(count("select count(*) from shifts where restaurant_id = ?", casa)).isEqualTo(1);
    }

    // ------------------------------------------------------------------- the Z-read against the money it covers

    @Test
    void theZReadsNetSalesAgreeWithThePaymentsAndWithTheSalesReportOverTheSameWindow() {
        String shiftId = openShift(cashier);
        String orderId = enterTakeoutOrder(cashier);
        tender(cashier, orderId, UUID.randomUUID(), TENDER, PRICE);
        close(cashier, shiftId, FLOAT + PRICE);

        Response zRead = takeZRead(manager, today());

        assertThat(zRead.status()).as(zRead.body()).isEqualTo(201);
        assertThat(zRead.<Integer>json("$.zNumber")).as("the first Z-read of a restaurant is number one")
                .isEqualTo(1);
        assertThat(zRead.<String>json("$.businessDate")).isEqualTo(today().toString());
        assertThat(zRead.<Integer>json("$.sales.saleCount")).isEqualTo(1);
        assertThat(zRead.<Integer>json("$.sales.grossCentavos")).isEqualTo((int) PRICE);
        assertThat(zRead.<Integer>json("$.sales.refundedCentavos")).isZero();
        assertThat(zRead.<Integer>json("$.sales.netSalesCentavos")).isEqualTo((int) PRICE);
        assertThat(zRead.<Integer>json("$.grandTotal.netCentavos"))
                .as("the first read's grand total is its own net").isEqualTo((int) PRICE);

        // Against the payments the same window recorded: the Z-read is a statement about stored rows, so the rows
        // are what it has to agree with.
        long collected = jdbc.queryForObject("select coalesce(sum(amount_centavos), 0) from payments "
                + "where restaurant_id = ? and status = 'PAID'", Long.class, casa);
        assertThat((long) zRead.<Integer>json("$.tenders.cashCentavos")).isEqualTo(collected);
        assertThat((long) zRead.<Integer>json("$.sales.netSalesCentavos")).isEqualTo(collected);
        // And against the report an owner reads for the same day, which is computed by a different query.
        Response sales = http.get("/api/staff/v1/reports/sales?from=" + today() + "&to=" + today(), admin);
        assertThat(sales.status()).as(sales.body()).isEqualTo(200);
        assertThat(sales.<Integer>json("$.totals.netSalesCentavos"))
                .as("two queries over one day's money must not disagree")
                .isEqualTo(zRead.<Integer>json("$.sales.netSalesCentavos"));
    }

    @Test
    void everyReceiptIsIssuedBeforeTheDayIsClosedOverIt() {
        String shiftId = openShift(cashier);
        tender(cashier, enterTakeoutOrder(cashier), UUID.randomUUID(), TENDER, PRICE);
        close(cashier, shiftId, FLOAT + PRICE);
        assertThat(count("select count(*) from receipts where restaurant_id = ?", casa))
                .as("nobody has read the receipt yet").isZero();

        Response zRead = takeZRead(manager, today());

        assertThat(zRead.<Integer>json("$.receipts.receiptCount")).isEqualTo(1);
        assertThat(zRead.<Integer>json("$.receipts.firstSequenceNumber")).isEqualTo(1);
        assertThat(zRead.<Integer>json("$.receipts.lastSequenceNumber")).isEqualTo(1);
        assertThat(count("select count(*) from receipts where restaurant_id = ?", casa))
                .as("the read issues the receipt of every sale it covers, so none is left unnumbered")
                .isEqualTo(1);
        assertThat(zRead.<String>json("$.notice")).as("a restaurant with no permit prints the honest heading")
                .containsIgnoringCase("not").containsIgnoringCase("accredit");
        assertThat(zRead.<Boolean>json("$.official")).isFalse();
    }

    @Test
    void theDayIsRefusedWhileADrawerIsStillOpenAndLockedOnceItIsClosed() {
        String shiftId = openShift(cashier);
        tender(cashier, enterTakeoutOrder(cashier), UUID.randomUUID(), TENDER, PRICE);

        Response tooEarly = takeZRead(manager, today());
        assertThat(tooEarly.status()).isEqualTo(409);
        assertThat(tooEarly.<String>json("$.type")).isEqualTo("urn:quickdish:problem:shift-open");

        close(cashier, shiftId, FLOAT + PRICE);
        assertThat(takeZRead(manager, today()).status()).isEqualTo(201);

        Response again = takeZRead(manager, today());
        assertThat(again.status()).as("a business date is closed once and for all").isEqualTo(409);
        assertThat(again.<String>json("$.type")).isEqualTo("urn:quickdish:problem:business-day-locked");
        Response afterLock = http.post("/api/staff/v1/shifts", cashier,
                """
                {"clientRequestId":"%s","openingFloatCentavos":%d}""".formatted(UUID.randomUUID(), FLOAT));
        assertThat(afterLock.status()).as("no drawer opens into a day that has been closed").isEqualTo(409);
        assertThat(afterLock.<String>json("$.type")).isEqualTo("urn:quickdish:problem:business-day-locked");
    }

    @Test
    void aZReadOfARestaurantWithNoSalesStillCloses() {
        String shiftId = openShift(cashier);
        close(cashier, shiftId, FLOAT);

        Response zRead = takeZRead(manager, today());

        assertThat(zRead.status()).as(zRead.body()).isEqualTo(201);
        assertThat(zRead.<Integer>json("$.sales.saleCount")).isZero();
        assertThat(zRead.<Integer>json("$.sales.netSalesCentavos")).isZero();
        assertThat(zRead.<Integer>json("$.receipts.receiptCount")).isZero();
        assertThat(zRead.<Integer>json("$.drawer.varianceCentavos")).isZero();
    }

    // ------------------------------------------------------------------------------------- tenant isolation

    @Test
    void anotherRestaurantSeesNoneOfThisOnesDrawerSaleOrDayClose() {
        String shiftId = openShift(cashier);
        String orderId = enterTakeoutOrder(cashier);
        tender(cashier, orderId, UUID.randomUUID(), TENDER, PRICE);
        close(cashier, shiftId, FLOAT + PRICE);
        String zReadId = takeZRead(manager, today()).json("$.zReadId");

        assertThat(http.get("/api/staff/v1/shifts/" + shiftId, azulAdmin).status())
                .as("another restaurant's drawer and an unknown id look exactly alike").isEqualTo(404);
        assertThat(http.get("/api/staff/v1/z-reads/" + zReadId, azulAdmin).status()).isEqualTo(404);
        assertThat(http.get("/api/staff/v1/shifts", azulAdmin).<List<Object>>json("$.items")).isEmpty();
        assertThat(http.get("/api/staff/v1/z-reads", azulAdmin).<List<Object>>json("$.items")).isEmpty();
        assertThat(http.get("/api/staff/v1/shifts/current", azulAdmin).status())
                .as("no drawer of its own is open").isEqualTo(204);
        // And the cash itself: the tender route of another restaurant's order is a 404, not a 403.
        assertThat(tender(azulAdmin, orderId, UUID.randomUUID(), TENDER, PRICE).status()).isEqualTo(404);
        assertThat(count("select count(*) from payments where restaurant_id = ?", azul)).isZero();
    }

    @Test
    void aZReadNumberIsPerRestaurantSoTheSecondTenantAlsoStartsAtOne() {
        String shiftId = openShift(cashier);
        close(cashier, shiftId, FLOAT);
        assertThat(takeZRead(manager, today()).<Integer>json("$.zNumber")).isEqualTo(1);

        String azulCashier = StaffTestTokens.issueFor(jwt, jdbc, azul, List.of("CASHIER"));
        String azulShift = openShift(azulCashier);
        close(azulCashier, azulShift, FLOAT);

        assertThat(takeZRead(azulAdmin, today()).<Integer>json("$.zNumber"))
                .as("a series is the restaurant's own, as a receipt number is").isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------- helpers

    private static LocalDate today() {
        return LocalDate.now(MANILA);
    }

    private String openShift(String token) {
        Response opened = http.post("/api/staff/v1/shifts", token,
                """
                {"clientRequestId":"%s","openingFloatCentavos":%d}""".formatted(UUID.randomUUID(), FLOAT));
        assertThat(opened.status()).as(opened.body()).isEqualTo(201);
        return opened.json("$.id");
    }

    private Response close(String token, String shiftId, long countedCentavos) {
        return http.post("/api/staff/v1/shifts/" + shiftId + "/close", token,
                """
                {"clientRequestId":"%s","countedCentavos":%d}"""
                        .formatted(UUID.randomUUID(), countedCentavos));
    }

    private Response takeZRead(String token, LocalDate businessDate) {
        return http.post("/api/staff/v1/z-reads", token,
                """
                {"clientRequestId":"%s","businessDate":"%s"}""".formatted(UUID.randomUUID(), businessDate));
    }

    private String enterTakeoutOrder(String token) {
        Response created = http.post("/api/staff/v1/orders", token, """
                {"clientRequestId":"%s","channel":"TAKEOUT","items":[{"productId":"%s","quantity":1}]}"""
                .formatted(UUID.randomUUID(), product));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        return created.json("$.orderId");
    }

    private Response tender(String token, String orderId, UUID key, long tendered, long expected) {
        return http.post("/api/staff/v1/orders/" + orderId + "/cash-payment", token, """
                {"clientRequestId":"%s","tenderedCentavos":%d,"expectedAmountDueCentavos":%d}"""
                .formatted(key, tendered, expected));
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)",
                id, slug + "-" + id);
        return id;
    }

    private UUID category(UUID tenant) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", id, tenant);
        return id;
    }

    private UUID product(UUID tenant, UUID categoryId, long price) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                + "display_position, available) values (?, ?, ?, 'Pancit Canton', ?, 0, true)",
                id, tenant, categoryId, price);
        return id;
    }

    private long count(String sql, UUID tenant) {
        return jdbc.queryForObject(sql, Long.class, tenant);
    }
}
