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
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.receipt.ReceiptItFixtures.Line;
import ph.quickdish.api.receipt.ReceiptItFixtures.SeededOrder;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The BIR invoice series: the prefix a restaurant's permit authorises, the number its series starts at, and what
 * happens to receipts already issued when either changes.
 *
 * <p>The counter underneath is untouched by any of it — gap-freedom is the counter's property and
 * {@code ReceiptNumberConcurrencyIT} proves it. What is asserted here is the presentation and the one-time offset
 * on top: a number is frozen on the receipt that printed it, a start cannot move once a receipt has been issued
 * under it, and numbers stay unique across a prefix change.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class InvoiceSeriesIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final Instant PAID_AT = Instant.now().minus(Duration.ofHours(1));
    private static final String SETTINGS = "/api/staff/v1/settings";

    @Autowired
    private JwtService jwt;
    @Autowired
    private JdbcTemplate jdbc;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID casaTable;
    private String admin;
    private int sequence;

    @BeforeEach
    void seedOneRestaurantWithATaxIdentity() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        sequence = 0;
        casa = ReceiptItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = ReceiptItFixtures.table(jdbc, casa, "Table 7");
        admin = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("ADMIN"));
    }

    // --------------------------------------------------------------------------------- the printed number

    @Test
    void aRestaurantWithNoSeriesPrintsTenBareDigitsExactlyAsItAlwaysHas() {
        String number = receiptNumberOf(paidOrder());

        assertThat(number).isEqualTo("0000000001");
        assertThat(jdbc.queryForObject("select series_prefix from receipts where restaurant_id = ?",
                String.class, casa)).isNull();
    }

    @Test
    void aSeriesPrefixAndStartAreBothPrintedAndBothFrozenOnTheReceipt() {
        setSeries("SI", 5_000L, null);

        String number = receiptNumberOf(paidOrder());

        assertThat(number).as("the first receipt of an authorised series is its first authorised number")
                .isEqualTo("SI0000005000");
        Map<String, Object> receipt = jdbc.queryForMap("select sequence_number, receipt_number, series_prefix, "
                + "bir_permit_number, bir_min from receipts where restaurant_id = ?", casa);
        assertThat(((Number) receipt.get("sequence_number")).longValue())
                .as("the counter is untouched by the series: it still counts from one").isEqualTo(1L);
        assertThat(receipt.get("receipt_number")).isEqualTo("SI0000005000");
        assertThat(receipt.get("series_prefix")).isEqualTo("SI");
    }

    @Test
    void theNumberOnAnIssuedReceiptNeverChangesWhenTheSeriesDoes() {
        setSeries("SI", 5_000L, null);
        SeededOrder first = paidOrder();
        assertThat(receiptNumberOf(first)).isEqualTo("SI0000005000");

        // The permit is reissued with a different prefix. What was printed was printed.
        Response changed = setSeries("OR", 5_000L, null);
        assertThat(changed.status()).as(changed.body()).isEqualTo(200);

        assertThat(receiptNumberOf(first)).as("a receipt already issued reads back as it was printed")
                .isEqualTo("SI0000005000");
        assertThat(receiptNumberOf(paidOrder())).as("and the next one carries the new prefix")
                .isEqualTo("OR0000005001");
        assertThat(jdbc.queryForList("select receipt_number from receipts where restaurant_id = ? "
                        + "order by sequence_number", String.class, casa))
                .as("so the two numbers are different numbers").doesNotHaveDuplicates()
                .containsExactly("SI0000005000", "OR0000005001");
    }

    @Test
    void aStartCannotMoveOnceAReceiptHasBeenIssuedUnderIt() {
        setSeries("SI", 5_000L, null);
        receiptNumberOf(paidOrder());

        Response moved = setSeries("SI", 9_000L, null);

        assertThat(moved.status()).as(moved.body()).isEqualTo(400);
        assertThat(moved.<String>json("$.type")).isEqualTo("urn:quickdish:problem:invoice-series-locked");
        assertThat(moved.<String>json("$.detail")).as("and the refusal says what can still change")
                .contains("prefix");
        assertThat(jdbc.queryForObject("select invoice_series_start from restaurants where id = ?", Long.class,
                casa)).as("nothing moved").isEqualTo(5_000L);
    }

    @Test
    void theSeriesIsReportedAsLockedOnceTheFirstNumberHasBeenSpent() {
        setSeries("SI", 5_000L, 5_999L);
        assertThat(http.get(SETTINGS, admin).<Boolean>json("$.tax.invoiceSeriesLocked"))
                .as("a series nobody has printed under can still be corrected").isFalse();

        receiptNumberOf(paidOrder());

        Response settings = http.get(SETTINGS, admin);
        assertThat(settings.<Boolean>json("$.tax.invoiceSeriesLocked")).isTrue();
        assertThat(settings.<Boolean>json("$.tax.invoiceSeriesExhausted")).isFalse();
        assertThat(settings.<String>json("$.tax.invoiceSeriesPrefix")).isEqualTo("SI");
        assertThat(settings.<Integer>json("$.tax.invoiceSeriesStart")).isEqualTo(5_000);
        assertThat(settings.<Integer>json("$.tax.invoiceSeriesEnd")).isEqualTo(5_999);
    }

    @Test
    void aSeriesThatHasRunOutIsReportedAsExhaustedAndStillNeverBlocksASale() {
        setSeries("SI", 5_000L, 5_000L);

        assertThat(receiptNumberOf(paidOrder())).isEqualTo("SI0000005000");
        assertThat(http.get(SETTINGS, admin).<Boolean>json("$.tax.invoiceSeriesExhausted"))
                .as("the last authorised number has been printed but not passed").isFalse();

        // The sale after the last authorised number: it is served, numbered and receipted, and the flag is what
        // tells the restaurant to apply for the next series. A refused sale would be the worse answer.
        assertThat(receiptNumberOf(paidOrder())).isEqualTo("SI0000005001");
        assertThat(http.get(SETTINGS, admin).<Boolean>json("$.tax.invoiceSeriesExhausted")).isTrue();
        assertThat(http.get(SETTINGS, admin).<Boolean>json("$.tax.invoiceSeriesLocked")).isTrue();
    }

    // ---------------------------------------------------------------------------- what the permit prints

    @Test
    void aLegacyPermitOfThreeHundredCharactersStillPrintsOnTheReceipt() {
        String permit = "PTU " + "9".repeat(290) + " 2026";
        Response saved = tax(permit, null, null, null);

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(saved.<String>json("$.tax.birPermit")).hasSize(permit.length());
        assertThat(receiptNumberOf(paidOrder())).isEqualTo("0000000001");
        assertThat(jdbc.queryForObject("select bir_permit from receipts where restaurant_id = ?", String.class,
                casa)).as("the permit is frozen on the receipt exactly as entered").isEqualTo(permit);
    }

    @Test
    void thePermitNumberMinAndSerialAreFrozenOnTheReceiptThatPrintedThem() {
        Response saved = tax(null, "FP012025-123-0001234-00001", "12345678901234", "SN-0001");
        assertThat(saved.status()).as(saved.body()).isEqualTo(200);

        receiptNumberOf(paidOrder());

        Map<String, Object> receipt = jdbc.queryForMap("select bir_permit_number, bir_min, bir_serial_number "
                + "from receipts where restaurant_id = ?", casa);
        assertThat(receipt.get("bir_permit_number")).isEqualTo("FP012025-123-0001234-00001");
        assertThat(receipt.get("bir_min")).isEqualTo("12345678901234");
        assertThat(receipt.get("bir_serial_number")).isEqualTo("SN-0001");
    }

    // ------------------------------------------------------------------------------------------ helpers

    private SeededOrder paidOrder() {
        return ReceiptItFixtures.paidOrder(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(Line.plain("Pancit", 1, 10_000)));
    }

    /** Reads the diner's own copy, which is what issues the receipt on its first call. */
    private String receiptNumberOf(SeededOrder order) {
        Response response = http.send("GET", "/api/public/v1/orders/" + order.publicId() + "/receipt", null, null,
                Map.of("X-Order-Token", order.token()));
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json("$.receiptNumber");
    }

    private Response setSeries(String prefix, Long start, Long end) {
        return settings("""
                "vatRegistration":"VAT_REGISTERED","registeredName":"Casa Verde Food Corp",
                "invoiceSeriesPrefix":"%s","invoiceSeriesStart":%d,"invoiceSeriesEnd":%s"""
                .formatted(prefix, start, end == null ? "null" : end.toString()));
    }

    private Response tax(String permit, String permitNumber, String min, String serial) {
        return settings("""
                "vatRegistration":"VAT_REGISTERED","registeredName":"Casa Verde Food Corp",
                "birPermit":%s,"birPermitNumber":%s,"birMin":%s,"birSerialNumber":%s"""
                .formatted(quoted(permit), quoted(permitNumber), quoted(min), quoted(serial)));
    }

    private static String quoted(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    /** A whole-document settings replace carrying the tax block under test and nothing else of interest. */
    private Response settings(String taxFields) {
        return http.send("PUT", SETTINGS, admin, """
                {"name":"Casa Verde","openingHours":[],"tax":{%s}}""".formatted(taxFields));
    }
}
