package ph.quickdish.api.reports;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.reports.ReportItFixtures.Charged;
import ph.quickdish.api.reports.ReportItFixtures.Line;
import ph.quickdish.api.reports.ReportItFixtures.SeededOrder;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The reports end to end against a real Postgres: what counts as a sale, that a report total is the sum of the
 * orders underneath it, that the VAT block equals the receipts it covers, that a refund lands on the day of the
 * sale, that no other restaurant's money is ever in the numbers, that only an administrator may read any of it,
 * and that an export is UTF-8 with a BOM and cannot carry a spreadsheet formula.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class ReportQueryIT {

    private static final String REPORTS = "/api/staff/v1/reports";
    private static final ZoneId MANILA = ZoneId.of("Asia/Manila");
    /** Two days ago at lunchtime in Manila, so the window is closed and the test does not rot with the calendar. */
    private static final LocalDate DAY_ONE = LocalDate.now(MANILA).minusDays(2);
    private static final LocalDate DAY_TWO = DAY_ONE.plusDays(1);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private TransactionTemplate transactions;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID casaTable;
    private UUID mains;
    private String admin;
    private String kitchen;
    private int sequence;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = ReportItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = ReportItFixtures.table(jdbc, casa, "Table 7");
        mains = ReportItFixtures.category(jdbc, casa, "Mains");
        admin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        kitchen = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("KITCHEN"));
        sequence = 0;
    }

    // -------------------------------------------------------------------------------------- reconciliation

    @Test
    void everySalesTotalEqualsTheSumOfTheOrdersUnderneathIt() {
        SeededOrder first = sale(DAY_ONE, 12, "gcash", List.of(Line.plain("Adobo", 2, 40000)),
                Charged.plain(40000));
        SeededOrder second = sale(DAY_ONE, 19, "card",
                List.of(Line.plain("Sisig", 1, 30000)), Charged.promoted(30000, 5000));
        SeededOrder third = sale(DAY_TWO, 13, "qrph", List.of(Line.plain("Pancit", 3, 54000)),
                Charged.plain(54000));
        // Neither of these is a sale: one never paid, one is still waiting for the diner.
        ReportItFixtures.order(jdbc, casa, casaTable, mains, ++sequence, at(DAY_TWO, 14),
                List.of(Line.plain("Lumpia", 1, 12000)), Charged.plain(12000), "CANCELLED", null, null, null);
        ReportItFixtures.order(jdbc, casa, casaTable, mains, ++sequence, at(DAY_TWO, 15),
                List.of(Line.plain("Halo-halo", 1, 15000)), Charged.plain(15000), "AWAITING_PAYMENT", "PENDING",
                null, null);

        Response response = http.get(salesPath(DAY_ONE, DAY_TWO), admin);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.header("Cache-Control")).contains("no-store");
        long expectedGross = first.grossCentavos() + second.grossCentavos() + third.grossCentavos();
        long expectedNet = first.payableCentavos() + second.payableCentavos() + third.payableCentavos();
        assertThat(((Number) response.json("$.totals.grossCentavos")).longValue()).isEqualTo(expectedGross);
        assertThat(((Number) response.json("$.totals.netSalesCentavos")).longValue()).isEqualTo(expectedNet);
        assertThat(((Number) response.json("$.totals.merchantDiscountCentavos")).longValue()).isEqualTo(5000);
        assertThat(((Number) response.json("$.totals.paidOrderCount")).longValue()).isEqualTo(3);
        assertThat(((Number) response.json("$.totals.averageOrderValueCentavos")).longValue())
                .isEqualTo(Math.round(expectedNet / 3d));
        assertThat((String) response.json("$.range.timeZone")).isEqualTo("Asia/Manila");
        // The product supports a service charge, and this restaurant charges none, so the column reads zero
        // rather than being absent: net sales are the payable amounts alone.
        assertThat((Boolean) response.json("$.serviceChargeSupported")).isTrue();
        assertThat(((Number) response.json("$.totals.serviceChargeCentavos")).longValue()).isZero();
        // The days add up to the window, which is the identity an owner reconciles a month by.
        List<Number> dayNet = response.json("$.days[*].totals.netSalesCentavos");
        assertThat(dayNet).hasSize(2);
        assertThat(dayNet.stream().mapToLong(Number::longValue).sum()).isEqualTo(expectedNet);
        List<Number> dayCounts = response.json("$.days[*].totals.paidOrderCount");
        assertThat(dayCounts.stream().mapToLong(Number::longValue).sum()).isEqualTo(3);
    }

    @Test
    void theVatBlockEqualsTheReceiptsItCovers() {
        SeededOrder first = sale(DAY_ONE, 12, "gcash", List.of(Line.plain("Adobo", 2, 40000)),
                Charged.plain(40000));
        SeededOrder second = sale(DAY_ONE, 18, "card", List.of(Line.plain("Sisig", 1, 30000)),
                Charged.plain(30000));
        // A receipt is issued on the first read, which is what the VAT amounts are summed from.
        assertThat(http.get("/api/staff/v1/orders/" + first.orderId() + "/receipt", admin).status()).isEqualTo(200);
        assertThat(http.get("/api/staff/v1/orders/" + second.orderId() + "/receipt", admin).status()).isEqualTo(200);
        Long issuedVat = jdbc.queryForObject(
                "select coalesce(sum(vat_amount_centavos), 0) from receipts where restaurant_id = ?", Long.class,
                casa);

        Response response = http.get(salesPath(DAY_ONE, DAY_ONE), admin);

        assertThat(issuedVat).isPositive();
        assertThat(((Number) response.json("$.totals.vatAmountCentavos")).longValue()).isEqualTo(issuedVat);
        assertThat(((Number) response.json("$.receiptedOrderCount")).longValue()).isEqualTo(2);
        assertThat(((Number) response.json("$.pendingReceiptCount")).longValue()).isZero();
    }

    @Test
    void aSaleWithNoReceiptYetIsInTheSalesFiguresAndNotInTheVatOnes() {
        sale(DAY_ONE, 12, "gcash", List.of(Line.plain("Adobo", 1, 20000)), Charged.plain(20000));

        Response response = http.get(salesPath(DAY_ONE, DAY_ONE), admin);

        assertThat(((Number) response.json("$.totals.paidOrderCount")).longValue()).isEqualTo(1);
        assertThat(((Number) response.json("$.totals.vatAmountCentavos")).longValue()).isZero();
        assertThat(((Number) response.json("$.pendingReceiptCount")).longValue()).isEqualTo(1);
    }

    @Test
    void aSuccessfulRefundIsSubtractedOnTheDayOfTheSaleAndAFailedOneIsNotSubtractedAtAll() {
        SeededOrder sale = sale(DAY_ONE, 12, "gcash", List.of(Line.plain("Adobo", 2, 40000)),
                Charged.plain(40000));
        UUID actor = ReportItFixtures.staffId(jdbc, casa);
        // Settled a day later: it still belongs to the sale it reversed, not to the day the money moved.
        ReportItFixtures.refund(jdbc, transactions, sale, actor, "SUCCEEDED", 10000, at(DAY_TWO, 9),
                at(DAY_TWO, 10));
        ReportItFixtures.refund(jdbc, transactions, sale, actor, "PENDING", 5000, at(DAY_TWO, 11), null);
        ReportItFixtures.refund(jdbc, transactions, sale, actor, "FAILED", 2500, at(DAY_TWO, 12), at(DAY_TWO, 12));

        Response response = http.get(salesPath(DAY_ONE, DAY_TWO), admin);

        assertThat(((Number) response.json("$.days[0].totals.refundedCentavos")).longValue()).isEqualTo(10000);
        assertThat(((Number) response.json("$.days[0].totals.refundPendingCentavos")).longValue()).isEqualTo(5000);
        assertThat(((Number) response.json("$.days[0].totals.netSalesCentavos")).longValue()).isEqualTo(30000);
        assertThat(((Number) response.json("$.days[1].totals.refundedCentavos")).longValue()).isZero();
        assertThat(((Number) response.json("$.totals.netSalesCentavos")).longValue()).isEqualTo(30000);
    }

    @Test
    void anotherRestaurantsSalesAreNeverInTheseNumbers() {
        UUID other = ReportItFixtures.restaurant(jdbc, "other-" + UUID.randomUUID());
        UUID otherTable = ReportItFixtures.table(jdbc, other, "Table 1");
        UUID otherCategory = ReportItFixtures.category(jdbc, other, "Mains");
        ReportItFixtures.paidOrder(jdbc, other, otherTable, otherCategory, 1, at(DAY_ONE, 12), "gcash",
                List.of(Line.plain("Adobo", 1, 99000)), Charged.plain(99000));
        sale(DAY_ONE, 13, "card", List.of(Line.plain("Sisig", 1, 30000)), Charged.plain(30000));

        Response response = http.get(salesPath(DAY_ONE, DAY_ONE), admin);

        assertThat(((Number) response.json("$.totals.grossCentavos")).longValue()).isEqualTo(30000);
        assertThat(((Number) response.json("$.totals.paidOrderCount")).longValue()).isEqualTo(1);
    }

    // ----------------------------------------------------------------------------------------- breakdowns

    @Test
    void theItemBreakdownCountsUnitsAndTheHourBreakdownUsesTheRestaurantsClock() {
        sale(DAY_ONE, 12, "gcash", List.of(Line.plain("Adobo", 2, 40000)), Charged.plain(40000));
        sale(DAY_ONE, 12, "card", List.of(Line.plain("Adobo", 1, 20000)), Charged.plain(20000));
        sale(DAY_ONE, 19, "qrph", List.of(Line.plain("Sisig", 1, 30000)), Charged.plain(30000));

        Response items = http.get(breakdownPath(DAY_ONE, DAY_ONE, "ITEM"), admin);
        Response hours = http.get(breakdownPath(DAY_ONE, DAY_ONE, "HOUR"), admin);

        assertThat((String) items.json("$.rows[0].label")).isEqualTo("Adobo");
        assertThat(((Number) items.json("$.rows[0].quantity")).longValue()).isEqualTo(3);
        assertThat(((Number) items.json("$.rows[0].netCentavos")).longValue()).isEqualTo(60000);
        assertThat(((Number) items.json("$.rows[0].paidOrderCount")).longValue()).isEqualTo(2);
        assertThat(((Number) items.json("$.totalRows")).longValue()).isEqualTo(2);
        assertThat((String) hours.json("$.rows[0].label")).isEqualTo("12:00-12:59");
        assertThat((String) hours.json("$.rows[1].label")).isEqualTo("19:00-19:59");
        List<Object> hourQuantities = hours.json("$.rows[*].quantity");
        assertThat(hourQuantities).containsOnlyNulls();
    }

    @Test
    void thePaymentMethodBreakdownAndReportAgreeOnWhatWasCollected() {
        sale(DAY_ONE, 12, "gcash", List.of(Line.plain("Adobo", 2, 40000)), Charged.plain(40000));
        sale(DAY_ONE, 13, "gcash", List.of(Line.plain("Sisig", 1, 30000)), Charged.plain(30000));
        sale(DAY_ONE, 14, "card", List.of(Line.plain("Pancit", 1, 25000)), Charged.plain(25000));

        Response breakdown = http.get(breakdownPath(DAY_ONE, DAY_ONE, "PAYMENT_METHOD"), admin);
        Response payments = http.get(REPORTS + "/payments?from=" + DAY_ONE + "&to=" + DAY_ONE, admin);

        assertThat((String) breakdown.json("$.rows[0].label")).isEqualTo("gcash");
        assertThat(((Number) breakdown.json("$.rows[0].netCentavos")).longValue()).isEqualTo(70000);
        assertThat(((Number) payments.json("$.collectedCentavos")).longValue()).isEqualTo(95000);
        assertThat(((Number) payments.json("$.netCollectedCentavos")).longValue()).isEqualTo(95000);
        assertThat((Boolean) payments.json("$.providerFeesAvailable")).isFalse();
        assertThat((Boolean) payments.json("$.payoutDataAvailable")).isFalse();
        List<Number> methodCollected = payments.json("$.methods[*].collectedCentavos");
        assertThat(methodCollected.stream().mapToLong(Number::longValue).sum()).isEqualTo(95000);
    }

    // ------------------------------------------------------------------------------- statutory discounts

    @Test
    void theStatutoryReportCountsClaimsAndCarriesNoPersonalData() {
        ReportItFixtures.order(jdbc, casa, casaTable, mains, ++sequence, at(DAY_ONE, 12),
                List.of(Line.eligible("Adobo", 1, 22400)),
                new Charged(0, 22400, 20000, 2400, 4000, 16000), "NEW", "PAID", "gcash", "SENIOR_CITIZEN");
        ReportItFixtures.order(jdbc, casa, casaTable, mains, ++sequence, at(DAY_ONE, 13),
                List.of(Line.eligible("Sisig", 1, 11200)),
                new Charged(0, 11200, 10000, 1200, 2000, 8000), "NEW", "PAID", "card", "PWD");

        Response response = http.get(REPORTS + "/statutory-discounts?from=" + DAY_ONE + "&to=" + DAY_ONE, admin);

        assertThat(response.status()).isEqualTo(200);
        assertThat(((Number) response.json("$.totals.claimCount")).longValue()).isEqualTo(2);
        assertThat(((Number) response.json("$.totals.verifiedCount")).longValue()).isEqualTo(2);
        assertThat(((Number) response.json("$.totals.discountCentavos")).longValue()).isEqualTo(6000);
        assertThat(((Number) response.json("$.totals.vatExemptCentavos")).longValue()).isEqualTo(3600);
        assertThat(response.body()).doesNotContain("maskedIdReference", "customerName", "****1234");
    }

    // ------------------------------------------------------------------------------------- exports

    @Test
    void anExportIsUtf8WithABomAndCannotCarryASpreadsheetFormula() {
        sale(DAY_ONE, 12, "gcash", List.of(Line.plain("=SUM(A1:A9)", 1, 20000)), Charged.plain(20000));

        Response response = http.get(REPORTS + "/breakdown/export.csv?from=" + DAY_ONE + "&to=" + DAY_ONE
                + "&dimension=ITEM", admin);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.header("Content-Type")).startsWith("text/csv");
        assertThat(response.header("Content-Disposition"))
                .isEqualTo("attachment; filename=\"quickdish-sales-by-item-" + DAY_ONE + "_" + DAY_ONE + ".csv\"");
        assertThat(response.header("Cache-Control")).contains("no-store");
        assertThat(response.body()).startsWith("\uFEFFItem,Paid orders");
        assertThat(response.body()).contains("'=SUM(A1:A9)").doesNotContain(",=SUM");
        assertThat(response.body()).contains("200.00").endsWith("\r\n");
    }

    @Test
    void theSalesExportCarriesOneRowPerDayAndATotal() {
        sale(DAY_ONE, 12, "gcash", List.of(Line.plain("Adobo", 2, 40000)), Charged.plain(40000));

        Response response = http.get(REPORTS + "/sales/export.csv?from=" + DAY_ONE + "&to=" + DAY_TWO, admin);

        List<String> lines = response.body().lines().toList();
        assertThat(lines).hasSize(4);
        assertThat(lines.get(1)).startsWith(DAY_ONE + ",1,400.00");
        assertThat(lines.get(2)).startsWith(DAY_TWO + ",0,0.00");
        assertThat(lines.get(3)).startsWith("Total,1,400.00");
    }

    // -------------------------------------------------------------------------------------- access and limits

    @Test
    void kitchenStaffReachNoReportAtAll() {
        for (String path : List.of(salesPath(DAY_ONE, DAY_ONE), breakdownPath(DAY_ONE, DAY_ONE, "ITEM"),
                REPORTS + "/payments?from=" + DAY_ONE + "&to=" + DAY_ONE,
                REPORTS + "/statutory-discounts?from=" + DAY_ONE + "&to=" + DAY_ONE,
                REPORTS + "/sales/export.csv?from=" + DAY_ONE + "&to=" + DAY_ONE,
                REPORTS + "/breakdown/export.csv?from=" + DAY_ONE + "&to=" + DAY_ONE + "&dimension=ITEM",
                REPORTS + "/payments/export.csv?from=" + DAY_ONE + "&to=" + DAY_ONE,
                REPORTS + "/statutory-discounts/export.csv?from=" + DAY_ONE + "&to=" + DAY_ONE)) {
            assertThat(http.get(path, kitchen).status()).as(path).isEqualTo(403);
            assertThat(http.get(path, null).status()).as(path).isEqualTo(401);
        }
    }

    @Test
    void anUnboundedOrBackwardsRangeIsRefused() {
        assertThat(http.get(salesPath(DAY_TWO, DAY_ONE), admin).status()).isEqualTo(400);
        assertThat(http.get(salesPath(DAY_ONE.minusDays(400), DAY_ONE), admin).status()).isEqualTo(400);
        assertThat(http.get(REPORTS + "/sales", admin).status()).isEqualTo(400);
        assertThat(http.get(breakdownPath(DAY_ONE, DAY_ONE, "NOT_A_DIMENSION"), admin).status()).isEqualTo(400);
    }

    private SeededOrder sale(LocalDate day, int hour, String method, List<Line> lines, Charged charged) {
        return ReportItFixtures.paidOrder(jdbc, casa, casaTable, mains, ++sequence, at(day, hour), method, lines,
                charged);
    }

    private static Instant at(LocalDate day, int hour) {
        return day.atStartOfDay(MANILA).plus(Duration.ofHours(hour)).toInstant();
    }

    private static String salesPath(LocalDate from, LocalDate to) {
        return REPORTS + "/sales?from=" + from + "&to=" + to;
    }

    private static String breakdownPath(LocalDate from, LocalDate to, String dimension) {
        return REPORTS + "/breakdown?from=" + from + "&to=" + to + "&dimension=" + dimension;
    }
}
