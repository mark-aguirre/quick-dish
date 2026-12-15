package ph.quickdish.api.receipt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.discount.ClaimEvidenceCipher;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.receipt.ReceiptItFixtures.Charged;
import ph.quickdish.api.receipt.ReceiptItFixtures.ClaimSeed;
import ph.quickdish.api.receipt.ReceiptItFixtures.Line;
import ph.quickdish.api.receipt.ReceiptItFixtures.SeededOrder;
import ph.quickdish.api.tenant.VatRegistration;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The receipt end to end against a real Postgres: what the first read issues, what every later read returns, who
 * may read it, what the amount block says for a plain, a statutory, a refunded and a non-VAT sale, what a print
 * records, and what the sweep issues for a sale nobody opened.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class ReceiptIssueIT {

    private static final String STAFF_ORDERS = "/api/staff/v1/orders";
    private static final String PUBLIC_ORDERS = "/api/public/v1/orders";
    /** An hour ago, so the sweep's window is open and the test does not rot with the calendar. */
    private static final Instant PAID_AT = Instant.now().minus(Duration.ofHours(1));

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private ClaimEvidenceCipher cipher;
    @Autowired
    private ReceiptIssueJob sweep;
    @Autowired
    private TransactionTemplate transactions;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID casaTable;
    private String admin;
    private String kitchen;
    private UUID staffId;
    private int sequence;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = ReceiptItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = ReceiptItFixtures.table(jdbc, casa, "Table 7");
        admin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        kitchen = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("KITCHEN"));
        staffId = ReceiptItFixtures.staffId(jdbc, casa);
        sequence = 0;
    }

    // ------------------------------------------------------------------------------ issue and immutability

    @Test
    void theFirstReadIssuesTheReceiptAndEveryLaterReadReturnsTheSameOne() {
        SeededOrder order = paidOrder(List.of(Line.plain("Chicken adobo", 2, 40_000),
                Line.plain("Soft drink", 1, 5_000)));

        Response first = diner(order);
        Response second = diner(order);
        Response staff = http.get(STAFF_ORDERS + "/" + order.orderId() + "/receipt", admin);

        assertThat(first.status()).as(first.body()).isEqualTo(200);
        assertThat(first.<String>json("$.receiptNumber")).isEqualTo("0000000001");
        assertThat(second.<String>json("$.receiptNumber")).isEqualTo("0000000001");
        assertThat(second.<String>json("$.issuedAt")).isEqualTo(first.json("$.issuedAt"));
        assertThat(staff.<String>json("$.receipt.receiptNumber")).isEqualTo("0000000001");
        assertThat(first.header("Cache-Control")).contains("no-store");
        assertThat(receiptCount(order)).isEqualTo(1);
    }

    @Test
    void aRestaurantThatNeverOpenedTheTaxCardStillIssuesWithItsTradeNameAndNoPermit() {
        SeededOrder order = paidOrder(List.of(Line.plain("Pancit", 1, 22_400)));

        Response receipt = diner(order);

        assertThat(receipt.<String>json("$.restaurant.registeredName")).isEqualTo("Casa Verde");
        assertThat(receipt.<String>json("$.restaurant.tradeName")).isEqualTo("Casa Verde");
        assertThat(receipt.<String>json("$.restaurant.tin")).isNull();
        assertThat(receipt.<Boolean>json("$.official")).isFalse();
        assertThat(receipt.<String>json("$.notice")).contains("not a BIR-accredited");
        assertThat(receipt.<String>json("$.currency")).isEqualTo("PHP");
    }

    @Test
    void theLegalIdentityIsFrozenWhenTheReceiptIsIssuedAndALaterEditNeverRewritesIt() {
        ReceiptItFixtures.taxIdentity(jdbc, casa, VatRegistration.VAT_REGISTERED, "Casa Verde Foods Inc.",
                "123456789000", "Permit 0123-456");
        SeededOrder order = paidOrder(List.of(Line.plain("Pancit", 1, 22_400)));
        Response issued = diner(order);

        ReceiptItFixtures.taxIdentity(jdbc, casa, VatRegistration.VAT_REGISTERED, "Renamed Holdings Inc.",
                "999888777", null);
        Response reread = diner(order);

        assertThat(issued.<String>json("$.restaurant.registeredName")).isEqualTo("Casa Verde Foods Inc.");
        assertThat(issued.<String>json("$.restaurant.tin")).isEqualTo("123-456-789-000");
        assertThat(issued.<Boolean>json("$.official")).isTrue();
        assertThat(reread.<String>json("$.restaurant.registeredName")).isEqualTo("Casa Verde Foods Inc.");
        assertThat(reread.<String>json("$.restaurant.tin")).isEqualTo("123-456-789-000");
        assertThat(reread.<String>json("$.restaurant.birPermit")).isEqualTo("Permit 0123-456");
    }

    @Test
    void numbersAreCountedPerRestaurantAndNotGlobally() {
        UUID azul = ReceiptItFixtures.restaurant(jdbc, "casa-azul-" + UUID.randomUUID());
        UUID azulTable = ReceiptItFixtures.table(jdbc, azul, "Table 1");
        SeededOrder casaFirst = paidOrder(List.of(Line.plain("Pancit", 1, 10_000)));
        SeededOrder casaSecond = paidOrder(List.of(Line.plain("Lumpia", 1, 12_000)));
        SeededOrder azulFirst = ReceiptItFixtures.paidOrder(jdbc, azul, azulTable, 1, PAID_AT,
                List.of(Line.plain("Sisig", 1, 18_000)));

        assertThat(diner(casaFirst).<String>json("$.receiptNumber")).isEqualTo("0000000001");
        assertThat(diner(casaSecond).<String>json("$.receiptNumber")).isEqualTo("0000000002");
        assertThat(diner(azulFirst).<String>json("$.receiptNumber")).isEqualTo("0000000001");
    }

    // ------------------------------------------------------------------------------------------- access

    @Test
    void everyWayOfNotHoldingTheOrderAnswersTheSame404() {
        SeededOrder order = paidOrder(List.of(Line.plain("Pancit", 1, 10_000)));
        SeededOrder other = paidOrder(List.of(Line.plain("Lumpia", 1, 12_000)));

        Response noToken = http.get(receiptPath(order), null);
        Response wrongToken = token(order.publicId(), "f".repeat(43));
        Response otherOrdersToken = token(order.publicId(), other.token());
        Response unknownOrder = token(UUID.randomUUID(), order.token());
        Response malformedId = token("not-a-uuid", order.token());

        for (Response response : List.of(noToken, wrongToken, otherOrdersToken, unknownOrder, malformedId)) {
            assertThat(response.status()).as(response.body()).isEqualTo(404);
            assertThat(response.<String>json("$.detail")).isEqualTo("The requested resource was not found.");
        }
    }

    @Test
    void anOrderWithNoConfirmedPaymentAnswers409AndConsumesNoNumber() {
        SeededOrder unpaid = ReceiptItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(Line.plain("Pancit", 1, 10_000)), "AWAITING_PAYMENT", "PENDING", "gcash",
                Charged.plain(10_000));
        // An abandoned checkout is driven to CANCELLED with no payment at all: order status must not be the gate.
        SeededOrder cancelledUnpaid = ReceiptItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(Line.plain("Lumpia", 1, 12_000)), "CANCELLED", null, null, Charged.plain(12_000));

        Response unpaidReceipt = diner(unpaid);
        Response cancelledReceipt = diner(cancelledUnpaid);
        Response staffReceipt = http.get(STAFF_ORDERS + "/" + cancelledUnpaid.orderId() + "/receipt", admin);
        Response print = http.post(STAFF_ORDERS + "/" + cancelledUnpaid.orderId() + "/receipt/prints", admin,
                "{}");

        for (Response response : List.of(unpaidReceipt, cancelledReceipt, staffReceipt, print)) {
            assertThat(response.status()).as(response.body()).isEqualTo(409);
            assertThat(response.<String>json("$.type"))
                    .isEqualTo("urn:quickdish:problem:receipt-not-available");
        }
        assertThat(counterOf(casa)).isNull();
    }

    @Test
    void anOrderCancelledAfterItWasPaidStillGetsAReceipt() {
        SeededOrder order = ReceiptItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(Line.plain("Pancit", 1, 10_000)), "CANCELLED", "PAID", "gcash", Charged.plain(10_000));

        Response receipt = diner(order);

        assertThat(receipt.status()).as(receipt.body()).isEqualTo(200);
        assertThat(receipt.<String>json("$.order.status")).isEqualTo("CANCELLED");
        assertThat(receipt.<String>json("$.order.cancelledAt")).isNotNull();
    }

    @Test
    void aKitchenTokenReachesNeitherStaffOperation() {
        SeededOrder order = paidOrder(List.of(Line.plain("Pancit", 1, 10_000)));

        Response read = http.get(STAFF_ORDERS + "/" + order.orderId() + "/receipt", kitchen);
        Response print = http.post(STAFF_ORDERS + "/" + order.orderId() + "/receipt/prints", kitchen, "{}");

        assertThat(read.status()).isEqualTo(403);
        assertThat(print.status()).isEqualTo(403);
    }

    @Test
    void anotherRestaurantsOrderIsTheSame404AsAnUnknownOne() {
        UUID azul = ReceiptItFixtures.restaurant(jdbc, "casa-azul-" + UUID.randomUUID());
        UUID azulTable = ReceiptItFixtures.table(jdbc, azul, "Table 1");
        SeededOrder foreign = ReceiptItFixtures.paidOrder(jdbc, azul, azulTable, 1, PAID_AT,
                List.of(Line.plain("Sisig", 1, 18_000)));

        Response foreignOrder = http.get(STAFF_ORDERS + "/" + foreign.orderId() + "/receipt", admin);
        Response unknownOrder = http.get(STAFF_ORDERS + "/" + UUID.randomUUID() + "/receipt", admin);

        assertThat(foreignOrder.status()).isEqualTo(404);
        assertThat(unknownOrder.status()).isEqualTo(404);
        assertThat(receiptCount(foreign)).isZero();
    }

    // ---------------------------------------------------------------------------------- the amount block

    @Test
    void aPlainVatableSaleReportsItsNetAndItsVat() {
        SeededOrder order = paidOrder(List.of(Line.plain("Chicken adobo", 1, 112_000)));

        Response receipt = diner(order);

        assertThat(receipt.<Integer>json("$.amounts.vatableSalesCentavos")).isEqualTo(100_000);
        assertThat(receipt.<Integer>json("$.amounts.vatAmountCentavos")).isEqualTo(12_000);
        assertThat(receipt.<Integer>json("$.amounts.nonVatSalesCentavos")).isZero();
        assertThat(receipt.<Integer>json("$.amounts.totalDueCentavos")).isEqualTo(112_000);
        assertThat(receipt.<Integer>json("$.amounts.refundedCentavos")).isZero();
        assertThat(receipt.<Integer>json("$.amounts.netOfRefundsCentavos")).isEqualTo(112_000);
        assertThat(receipt.<String>json("$.payment.method")).isEqualTo("gcash");
        assertThat(receipt.<String>json("$.payment.maskedProviderId")).startsWith("pay_****");
        assertThat(receipt.<String>json("$.statutoryDiscount")).isNull();
        assertThat(receipt.<List<Object>>json("$.lines")).hasSize(1);
        assertThat(receipt.<String>json("$.lines[0].taxTreatment")).isEqualTo("VATABLE");
    }

    @Test
    void aStatutoryOrderMatchesItsSnapshotToTheCentavoAndNamesTheClaimOnlyToStaff() {
        // P1,120.00 of eligible VATable food: the claim removed P120.00 of VAT and discounted the P1,000.00.
        SeededOrder order = ReceiptItFixtures.order(jdbc, cipher, casa, casaTable, ++sequence, PAID_AT,
                List.of(Line.eligible("Chicken adobo", 1, 112_000)), "NEW", "PAID", "gcash",
                new Charged(VatRegistration.VAT_REGISTERED, 0, 112_000, 100_000, 12_000, 20_000, 80_000),
                new ClaimSeed("SENIOR_CITIZEN", "Maria Santos", "SC-123456", staffId));

        Response dinerCopy = diner(order);
        Response staffCopy = http.get(STAFF_ORDERS + "/" + order.orderId() + "/receipt", admin);

        assertThat(dinerCopy.<Integer>json("$.amounts.vatableSalesCentavos")).isZero();
        assertThat(dinerCopy.<Integer>json("$.amounts.vatAmountCentavos")).isZero();
        assertThat(dinerCopy.<Integer>json("$.amounts.vatExemptSalesCentavos")).isEqualTo(100_000);
        assertThat(dinerCopy.<Integer>json("$.amounts.statutoryDiscountCentavos")).isEqualTo(20_000);
        assertThat(dinerCopy.<Integer>json("$.amounts.totalDueCentavos")).isEqualTo(80_000);
        assertThat(dinerCopy.<String>json("$.statutoryDiscount.type")).isEqualTo("SENIOR_CITIZEN");
        assertThat(dinerCopy.<String>json("$.statutoryDiscount.status")).isEqualTo("VERIFIED");
        assertThat(dinerCopy.<String>json("$.statutoryDiscount.maskedIdReference")).endsWith("3456");
        // The diner's copy never carries the holder's name; the restaurant's copy does.
        assertThat(dinerCopy.body()).doesNotContain("Maria Santos");
        assertThat(staffCopy.<String>json("$.statutoryCustomerName")).isEqualTo("Maria Santos");
    }

    @Test
    void anEligibleZeroRatedLineIsReportedUnderZeroRatedSales() {
        SeededOrder order = ReceiptItFixtures.order(jdbc, cipher, casa, casaTable, ++sequence, PAID_AT,
                List.of(new Line("Export rice", 1, 20_000, TaxTreatment.ZERO_RATED, true)), "NEW", "PAID",
                "gcash", new Charged(VatRegistration.VAT_REGISTERED, 0, 20_000, 20_000, 0, 4_000, 16_000),
                new ClaimSeed("PWD", "Jose Cruz", "PWD-7788", staffId));

        Response receipt = diner(order);

        assertThat(receipt.<Integer>json("$.amounts.zeroRatedSalesCentavos")).isEqualTo(20_000);
        assertThat(receipt.<Integer>json("$.amounts.vatExemptSalesCentavos")).isZero();
        assertThat(receipt.<Integer>json("$.amounts.totalDueCentavos")).isEqualTo(16_000);
    }

    @Test
    void aNonVatRestaurantPrintsItsWholeSaleAsNonVatSales() {
        ReceiptItFixtures.taxIdentity(jdbc, casa, VatRegistration.NON_VAT, "Casa Verde Foods Inc.", "123456789",
                null);
        SeededOrder order = ReceiptItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(Line.plain("Chicken adobo", 1, 112_000)), "NEW", "PAID", "gcash",
                Charged.nonVat(112_000));

        Response receipt = diner(order);

        assertThat(receipt.<String>json("$.restaurant.vatRegistration")).isEqualTo("NON_VAT");
        assertThat(receipt.<Integer>json("$.amounts.nonVatSalesCentavos")).isEqualTo(112_000);
        assertThat(receipt.<Integer>json("$.amounts.vatableSalesCentavos")).isZero();
        assertThat(receipt.<Integer>json("$.amounts.vatAmountCentavos")).isZero();
        assertThat(receipt.<Integer>json("$.amounts.vatExemptSalesCentavos")).isZero();
        assertThat(receipt.<Integer>json("$.amounts.zeroRatedSalesCentavos")).isZero();
    }

    @Test
    void anOrderPlacedBeforeTheSwitchToNonVatStillPrintsItsVatBreakdown() {
        SeededOrder sold = paidOrder(List.of(Line.plain("Chicken adobo", 1, 112_000)));
        ReceiptItFixtures.taxIdentity(jdbc, casa, VatRegistration.NON_VAT, "Casa Verde Foods Inc.", null, null);

        Response receipt = diner(sold);

        assertThat(receipt.<String>json("$.restaurant.vatRegistration")).isEqualTo("VAT_REGISTERED");
        assertThat(receipt.<Integer>json("$.amounts.vatableSalesCentavos")).isEqualTo(100_000);
        assertThat(receipt.<Integer>json("$.amounts.vatAmountCentavos")).isEqualTo(12_000);
    }

    // -------------------------------------------------------------------------------------- credit notes

    @Test
    void aByLineRefundCreditsTheClassesOfTheLineItTookBack() {
        SeededOrder order = paidOrder(List.of(Line.plain("Chicken adobo", 2, 112_000),
                new Line("Export rice", 1, 20_000, TaxTreatment.ZERO_RATED, false)));
        UUID refund = ReceiptItFixtures.refund(jdbc, transactions, order, staffId, "LINES", "SUCCEEDED", 20_000, 20_000, 0, 0,
                0, PAID_AT.plusSeconds(600));
        ReceiptItFixtures.refundLine(jdbc, order, refund, order.line(1), 1, 20_000, 20_000);

        Response receipt = diner(order);

        assertThat(receipt.<List<Object>>json("$.creditNotes")).hasSize(1);
        assertThat(receipt.<String>json("$.creditNotes[0].creditNoteNumber")).isEqualTo("0000000001-CN1");
        assertThat(receipt.<Integer>json("$.creditNotes[0].zeroRatedSalesCentavos")).isEqualTo(20_000);
        assertThat(receipt.<Integer>json("$.creditNotes[0].vatableSalesCentavos")).isZero();
        assertThat(receipt.<Integer>json("$.creditNotes[0].vatAmountCentavos")).isZero();
        assertThat(receipt.<String>json("$.creditNotes[0].status")).isEqualTo("SUCCEEDED");
        assertThat(receipt.<List<String>>json("$.creditNotes[0].lines[*].name")).containsExactly("Export rice");
        // The sale itself is unchanged; what went back is stated beside it.
        assertThat(receipt.<Integer>json("$.amounts.totalDueCentavos")).isEqualTo(132_000);
        assertThat(receipt.<Integer>json("$.amounts.refundedCentavos")).isEqualTo(20_000);
        assertThat(receipt.<Integer>json("$.amounts.netOfRefundsCentavos")).isEqualTo(112_000);
        // No staff note and no provider claim link ever reaches a receipt.
        assertThat(receipt.body()).doesNotContain("note").doesNotContain("claimLink");
    }

    @Test
    void aFullRefundTakesItsClassesFromTheReceiptsOwnMix() {
        SeededOrder order = paidOrder(List.of(Line.plain("Chicken adobo", 1, 112_000)));
        ReceiptItFixtures.refund(jdbc, transactions, order, staffId, "FULL", "SUCCEEDED", 112_000, 112_000, 0, 0, 0,
                PAID_AT.plusSeconds(600));

        Response receipt = diner(order);

        assertThat(receipt.<Integer>json("$.creditNotes[0].vatableSalesCentavos")).isEqualTo(100_000);
        assertThat(receipt.<Integer>json("$.creditNotes[0].vatAmountCentavos")).isEqualTo(12_000);
        assertThat(receipt.<List<Object>>json("$.creditNotes[0].lines")).isEmpty();
        assertThat(receipt.<Integer>json("$.amounts.netOfRefundsCentavos")).isZero();
    }

    @Test
    void aFailedRefundIsAbsentAndNeverShiftsTheNextCreditNotesNumber() {
        SeededOrder order = paidOrder(List.of(Line.plain("Chicken adobo", 4, 120_000)));
        ReceiptItFixtures.refund(jdbc, transactions, order, staffId, "AMOUNT", "FAILED", 10_000, 10_000, 0, 0, 0,
                PAID_AT.plusSeconds(600));
        ReceiptItFixtures.refund(jdbc, transactions, order, staffId, "AMOUNT", "SUCCEEDED", 20_000, 20_000, 0, 0, 0,
                PAID_AT.plusSeconds(700));
        ReceiptItFixtures.refund(jdbc, transactions, order, staffId, "AMOUNT", "PENDING", 30_000, 30_000, 0, 0, 0,
                PAID_AT.plusSeconds(800));

        Response receipt = diner(order);

        // The ordinal runs over every refund row, so the failed one's number is skipped and never reused.
        assertThat(receipt.<List<String>>json("$.creditNotes[*].creditNoteNumber"))
                .containsExactly("0000000001-CN2", "0000000001-CN3");
        assertThat(receipt.<List<String>>json("$.creditNotes[*].status"))
                .containsExactly("SUCCEEDED", "PENDING");
        // A refund on its way back has not landed, so it counts in neither total.
        assertThat(receipt.<Integer>json("$.amounts.refundedCentavos")).isEqualTo(20_000);
        assertThat(receipt.<Integer>json("$.amounts.netOfRefundsCentavos")).isEqualTo(100_000);
    }

    // -------------------------------------------------------------------------------------------- prints

    @Test
    void theFirstPrintIsNotAReprintAndTheSecondIsAndBothNameTheStaffMember() {
        SeededOrder order = paidOrder(List.of(Line.plain("Pancit", 1, 10_000)));

        Response first = http.post(STAFF_ORDERS + "/" + order.orderId() + "/receipt/prints", admin, "{}");
        Response second = http.post(STAFF_ORDERS + "/" + order.orderId() + "/receipt/prints", admin, "{}");
        Response staffCopy = http.get(STAFF_ORDERS + "/" + order.orderId() + "/receipt", admin);

        assertThat(first.status()).as(first.body()).isEqualTo(201);
        assertThat(first.<Boolean>json("$.reprint")).isFalse();
        assertThat(first.<String>json("$.printedByName")).isEqualTo("Test Staff");
        assertThat(second.<Boolean>json("$.reprint")).isTrue();
        assertThat(staffCopy.<Boolean>json("$.reprint")).isTrue();
        assertThat(staffCopy.<List<Object>>json("$.prints")).hasSize(2);
        // A print of an unread receipt issues it first, so a paid order never answers 404 here.
        assertThat(staffCopy.<String>json("$.receipt.receiptNumber")).isEqualTo("0000000001");
    }

    @Test
    void aDinerReadingTheReceiptRecordsNoPrint() {
        SeededOrder order = paidOrder(List.of(Line.plain("Pancit", 1, 10_000)));

        diner(order);
        diner(order);
        Response staffCopy = http.get(STAFF_ORDERS + "/" + order.orderId() + "/receipt", admin);

        assertThat(staffCopy.<List<Object>>json("$.prints")).isEmpty();
        assertThat(staffCopy.<Boolean>json("$.reprint")).isFalse();
    }

    // ----------------------------------------------------------------------- the order payloads and the sweep

    @Test
    void theOrderPayloadsSayWhetherAReceiptCanBeReadAndWhichNumberItHas() {
        SeededOrder paid = paidOrder(List.of(Line.plain("Pancit", 1, 10_000)));
        SeededOrder unpaid = ReceiptItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(Line.plain("Lumpia", 1, 12_000)), "AWAITING_PAYMENT", "PENDING", "gcash",
                Charged.plain(12_000));

        Response beforeIssue = http.get(STAFF_ORDERS + "/" + paid.orderId(), admin);
        diner(paid);
        Response afterIssue = http.get(STAFF_ORDERS + "/" + paid.orderId(), admin);

        assertThat(beforeIssue.<String>json("$.receiptNumber")).isNull();
        assertThat(afterIssue.<String>json("$.receiptNumber")).isEqualTo("0000000001");
        assertThat(status(paid).<Boolean>json("$.receiptAvailable")).isTrue();
        assertThat(status(unpaid).<Boolean>json("$.receiptAvailable")).isFalse();
    }

    @Test
    void theSweepIssuesForPaidOrdersNobodyOpenedInThePaidOrder() {
        SeededOrder older = paidOrder(List.of(Line.plain("Pancit", 1, 10_000)));
        SeededOrder newer = paidOrder(List.of(Line.plain("Lumpia", 1, 12_000)));
        SeededOrder unpaid = ReceiptItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(Line.plain("Sisig", 1, 18_000)), "AWAITING_PAYMENT", "PENDING", "gcash",
                Charged.plain(18_000));
        ReceiptItFixtures.paidAt(jdbc, older.paymentId(), PAID_AT.minus(Duration.ofMinutes(30)));
        ReceiptItFixtures.paidAt(jdbc, newer.paymentId(), PAID_AT.minus(Duration.ofMinutes(10)));

        int issued = sweep.sweep(Instant.now());

        assertThat(issued).isEqualTo(2);
        assertThat(numberOf(older)).isEqualTo("0000000001");
        assertThat(numberOf(newer)).isEqualTo("0000000002");
        assertThat(receiptCount(unpaid)).isZero();
        // A second pass finds nothing left to do and issues no further number.
        assertThat(sweep.sweep(Instant.now())).isZero();
        assertThat(counterOf(casa)).isEqualTo(2L);
    }

    // ------------------------------------------------------------------------------------------- helpers

    private SeededOrder paidOrder(List<Line> lines) {
        return ReceiptItFixtures.paidOrder(jdbc, casa, casaTable, ++sequence, PAID_AT, lines);
    }

    private Response diner(SeededOrder order) {
        return token(order.publicId(), order.token());
    }

    private Response token(Object publicId, String token) {
        return http.send("GET", PUBLIC_ORDERS + "/" + publicId + "/receipt", null, null,
                Map.of("X-Order-Token", token));
    }

    private Response status(SeededOrder order) {
        return http.send("GET", PUBLIC_ORDERS + "/" + order.publicId(), null, null,
                Map.of("X-Order-Token", order.token()));
    }

    private static String receiptPath(SeededOrder order) {
        return PUBLIC_ORDERS + "/" + order.publicId() + "/receipt";
    }

    private int receiptCount(SeededOrder order) {
        return jdbc.queryForObject("select count(*) from receipts where restaurant_id = ? and order_id = ?",
                Integer.class, order.restaurantId(), order.orderId());
    }

    private String numberOf(SeededOrder order) {
        return jdbc.queryForObject("select receipt_number from receipts where restaurant_id = ? and order_id = ?",
                String.class, order.restaurantId(), order.orderId());
    }

    private Long counterOf(UUID restaurantId) {
        List<Long> counters = jdbc.queryForList(
                "select last_number from restaurant_receipt_counters where restaurant_id = ?", Long.class,
                restaurantId);
        return counters.isEmpty() ? null : counters.get(0);
    }
}
