package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * A restaurant's own settings through the real HTTP route: what a fresh tenant reads, what a save replaces, who is
 * allowed in, and that one restaurant can never read or change another's. The pause switch is here too, because it
 * is the one operation whose idempotence a diner would feel.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
// Every request in this class comes from the loopback address, so the whole class looks like one client to the
// rate limiter. The budgets are not what these tests are about; RateLimitIT asserts them instead.
@org.springframework.test.context.TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class RestaurantSettingsIT {

    private static final String SETTINGS = "/api/staff/v1/settings";
    private static final String PAUSE = SETTINGS + "/ordering/pause";
    private static final String RESUME = SETTINGS + "/ordering/resume";
    private static final String SECRET_KEY = "sk_test_CasaVerdeSecretKey00000001";
    private static final String WEBHOOK_SECRET = "whsk_CasaVerdeWebhookSecret01";
    private static final String LOGO_REFUSED = "logoImageId does not refer to an image uploaded by this restaurant.";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private PaymentCredentialService credentials;
    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private UUID casaId;
    private UUID azulId;
    private String casaAdmin;
    private String casaKitchen;
    private String azulAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
        casaAdmin = token(casaId, "ADMIN");
        casaKitchen = token(casaId, "KITCHEN");
        azulAdmin = token(azulId, "ADMIN");
    }

    // ------------------------------------------------------------------------------------------------ reading

    @Test
    void aFreshRestaurantTakesOrdersWithNoLogoNoHoursAndNoMethodChoice() {
        Response settings = get(SETTINGS, casaAdmin);

        assertThat(settings.status()).as(settings.body()).isEqualTo(200);
        assertThat(settings.header("Cache-Control")).contains("no-store");
        assertThat(settings.<String>json("$.name")).isEqualTo("Casa Verde");
        assertThat(settings.<String>json("$.slug")).isEqualTo("casa-verde");
        assertThat((Object) settings.json("$.logoImageId")).isNull();
        assertThat(settings.<List<Object>>json("$.openingHours")).isEmpty();
        assertThat(settings.<String>json("$.timeZone")).isEqualTo("Asia/Manila");
        assertThat(settings.<Boolean>json("$.openNow")).isFalse();
        assertThat(settings.<List<String>>json("$.paymentMethods.supported")).isEmpty();
        assertThat((Object) settings.json("$.paymentMethods.selected")).isNull();
        assertThat(settings.<List<String>>json("$.paymentMethods.effective")).isEmpty();
        assertThat(settings.<Boolean>json("$.ordering.acceptingOrders")).isTrue();
        assertThat((Object) settings.json("$.ordering.pausedAt")).isNull();
        assertThat((Object) settings.json("$.ordering.note")).isNull();
        assertThat(settings.<String>json("$.updatedAt")).isNotEmpty();
    }

    @Test
    void whatThePayMongoSetupSupportsIsTheCeilingTheRestaurantPicksFrom() {
        storeCredentials(casaId, List.of("card", "gcash", "qrph"));

        Response settings = get(SETTINGS, casaAdmin);

        assertThat(settings.<List<String>>json("$.paymentMethods.supported"))
                .containsExactly("card", "gcash", "qrph");
        assertThat(settings.<List<String>>json("$.paymentMethods.effective"))
                .as("no choice yet, so checkout offers the whole setup").containsExactly("card", "gcash", "qrph");
    }

    @Test
    void theResponseCarriesNoSecretStorageKeyOrOtherTenantsIdentity(CapturedOutput output) {
        storeCredentials(casaId, List.of("card"));
        UUID logo = image(casaId);
        assertThat(put(SETTINGS, casaAdmin, settingsBody("Casa Verde", logo, hours(1, "11:00", "22:00"),
                "[\"card\"]")).status()).isEqualTo(200);

        Response settings = get(SETTINGS, casaAdmin);

        assertThat(settings.body()).doesNotContain(SECRET_KEY).doesNotContain(WEBHOOK_SECRET)
                .doesNotContain("sk_test").doesNotContain("whsk_").doesNotContain("hook_")
                .doesNotContain("restaurants/").doesNotContain("objectKey").doesNotContain("object_key")
                .doesNotContain(casaId.toString()).doesNotContain(azulId.toString())
                .doesNotContain("casa-azul");
        assertThat(output.getAll()).doesNotContain(SECRET_KEY).doesNotContain(WEBHOOK_SECRET);
    }

    // ------------------------------------------------------------------------------------------------- saving

    @Test
    void aSaveReplacesTheNameTheHoursTheMethodsAndTheLogoAndIsReadBack() {
        storeCredentials(casaId, List.of("card", "gcash", "qrph"));
        UUID logo = image(casaId);

        Response saved = put(SETTINGS, casaAdmin, settingsBody("Casa Verde Kitchen", logo,
                hours(1, "11:00", "14:00") + "," + hours(1, "17:00", "24:00") + "," + hours(6, "00:00", "02:00"),
                "[\"gcash\",\"card\"]"));

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(saved.<String>json("$.name")).isEqualTo("Casa Verde Kitchen");
        assertThat(saved.<String>json("$.logoImageId")).isEqualTo(logo.toString());
        assertThat(saved.<List<String>>json("$.paymentMethods.selected")).containsExactly("card", "gcash");
        assertThat(saved.<List<String>>json("$.paymentMethods.effective")).containsExactly("card", "gcash");

        Response reread = get(SETTINGS, casaAdmin);
        assertThat(reread.<List<Integer>>json("$.openingHours[*].dayOfWeek")).containsExactly(1, 1, 6);
        assertThat(reread.<List<String>>json("$.openingHours[*].opensAt"))
                .containsExactly("11:00", "17:00", "00:00");
        assertThat(reread.<List<String>>json("$.openingHours[*].closesAt"))
                .containsExactly("14:00", "24:00", "02:00");
        assertThat(reread.<String>json("$.name")).isEqualTo("Casa Verde Kitchen");
        assertThat(reread.<String>json("$.slug")).as("the slug is read-only").isEqualTo("casa-verde");
        assertThat(count("select count(*) from restaurant_opening_hours where restaurant_id = '%s'".formatted(casaId)))
                .isEqualTo(3);
    }

    @Test
    void aSecondSaveWithFewerWindowsDeletesTheOnesItLeftOut() {
        put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null,
                hours(1, "11:00", "14:00") + "," + hours(2, "11:00", "14:00"), "null"));

        Response saved = put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, hours(2, "12:00", "15:00"),
                "null"));

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(saved.<List<Integer>>json("$.openingHours[*].dayOfWeek")).containsExactly(2);
        assertThat(saved.<List<String>>json("$.openingHours[*].opensAt")).containsExactly("12:00");
        assertThat(count("select count(*) from restaurant_opening_hours")).isEqualTo(1);
    }

    @Test
    void aWindowMayKeepItsOpeningTimeAndChangeOnlyWhenItCloses() {
        put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, hours(1, "11:00", "14:00"), "null"));

        Response saved = put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, hours(1, "11:00", "15:00"),
                "null"));

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(saved.<List<String>>json("$.openingHours[*].closesAt")).containsExactly("15:00");
        assertThat(count("select count(*) from restaurant_opening_hours")).isEqualTo(1);
        assertThat(get(SETTINGS, casaAdmin).<List<String>>json("$.openingHours[*].closesAt"))
                .containsExactly("15:00");
    }

    @Test
    void clearingTheLogoAndTheMethodChoiceIsASaveLikeAnyOther() {
        storeCredentials(casaId, List.of("card", "gcash"));
        UUID logo = image(casaId);
        put(SETTINGS, casaAdmin, settingsBody("Casa Verde", logo, "", "[\"card\"]"));

        Response cleared = put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, "", "null"));

        assertThat(cleared.status()).as(cleared.body()).isEqualTo(200);
        assertThat((Object) cleared.json("$.logoImageId")).isNull();
        assertThat((Object) cleared.json("$.paymentMethods.selected")).isNull();
        assertThat(cleared.<List<String>>json("$.paymentMethods.effective")).containsExactly("card", "gcash");
    }

    @Test
    void openNowIsAnsweredFromThePublishedHoursAndNeverStopsOrdering() {
        put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, everyDay("00:00", "24:00"), "null"));

        Response open = get(SETTINGS, casaAdmin);

        assertThat(open.<Boolean>json("$.openNow")).isTrue();
        assertThat(open.<Boolean>json("$.ordering.acceptingOrders")).isTrue();

        put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, "", "null"));
        Response noHours = get(SETTINGS, casaAdmin);
        assertThat(noHours.<Boolean>json("$.openNow")).isFalse();
        assertThat(noHours.<Boolean>json("$.ordering.acceptingOrders"))
                .as("hours are informational; only the switch stops orders").isTrue();
    }

    // --------------------------------------------------------------------------------------------- refusals

    @Test
    void anInvalidDocumentIsRefusedWithoutChangingAnything() {
        storeCredentials(casaId, List.of("card", "gcash"));
        put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, hours(1, "11:00", "14:00"), "[\"card\"]"));

        Map<String, String> refused = new java.util.LinkedHashMap<>();
        refused.put("a blank name", settingsBody("   ", null, "", "null"));
        refused.put("a name of 121 characters", settingsBody("x".repeat(121), null, "", "null"));
        refused.put("a day outside the week", settingsBody("Casa Verde", null, hours(8, "11:00", "14:00"), "null"));
        refused.put("an opening time that is not a clock reading",
                settingsBody("Casa Verde", null, hours(1, "9:00", "14:00"), "null"));
        refused.put("midnight as an opening time", settingsBody("Casa Verde", null, hours(1, "24:00", "24:00"),
                "null"));
        refused.put("a window that closes before it opens",
                settingsBody("Casa Verde", null, hours(1, "14:00", "11:00"), "null"));
        refused.put("a window that closes when it opens",
                settingsBody("Casa Verde", null, hours(1, "14:00", "14:00"), "null"));
        refused.put("three windows on one day", settingsBody("Casa Verde", null,
                hours(1, "08:00", "10:00") + "," + hours(1, "11:00", "14:00") + "," + hours(1, "17:00", "22:00"),
                "null"));
        refused.put("two windows that overlap", settingsBody("Casa Verde", null,
                hours(1, "11:00", "15:00") + "," + hours(1, "14:00", "22:00"), "null"));
        refused.put("fifteen windows", settingsBody("Casa Verde", null,
                everyDay("08:00", "10:00") + "," + everyDay("11:00", "14:00") + "," + hours(7, "20:00", "22:00"),
                "null"));
        refused.put("a method that does not exist", settingsBody("Casa Verde", null, "", "[\"bitcoin\"]"));
        refused.put("a method in the wrong case", settingsBody("Casa Verde", null, "", "[\"CARD\"]"));
        refused.put("no method at all", settingsBody("Casa Verde", null, "", "[]"));
        refused.put("a method the PayMongo setup does not support",
                settingsBody("Casa Verde", null, "", "[\"card\",\"qrph\"]"));
        refused.put("missing opening hours", "{\"name\":\"Casa Verde\"}");
        refused.put("the pause switch, which is not part of this document",
                "{\"name\":\"Casa Verde\",\"openingHours\":[],\"acceptingOrders\":true,\"tax\":"
                        + taxBody("Casa Verde", null, null) + "}");
        refused.put("missing tax, which the document replaces like every other block",
                "{\"name\":\"Casa Verde\",\"openingHours\":[],\"paymentMethods\":null}");
        refused.put("a TIN that is not 9 or 12 digits", settingsBody("Casa Verde", null, "", "null",
                taxBody("Casa Verde", "1234567890", null)));
        refused.put("a blank registered name", settingsBody("Casa Verde", null, "", "null",
                taxBody(" ", "123456789", null)));
        refused.put("a body that is not JSON", "{not json");

        refused.forEach((reason, body) -> {
            Response response = put(SETTINGS, casaAdmin, body);
            assertThat(response.status()).as(reason).isEqualTo(400);
            assertThat(response.header("Content-Type")).as(reason).startsWith("application/problem+json");
        });

        Response unchanged = get(SETTINGS, casaAdmin);
        assertThat(unchanged.<String>json("$.name")).isEqualTo("Casa Verde");
        assertThat(unchanged.<List<Integer>>json("$.openingHours[*].dayOfWeek")).containsExactly(1);
        assertThat(unchanged.<List<String>>json("$.paymentMethods.selected")).containsExactly("card");
    }

    @Test
    void anUnknownImageAndAnotherRestaurantsImageAreRefusedWithTheSameMessage() {
        UUID foreign = image(azulId);
        UUID unknown = UUID.randomUUID();

        Response foreignLogo = put(SETTINGS, casaAdmin, settingsBody("Casa Verde", foreign, "", "null"));
        Response unknownLogo = put(SETTINGS, casaAdmin, settingsBody("Casa Verde", unknown, "", "null"));

        assertThat(foreignLogo.status()).isEqualTo(400);
        assertThat(unknownLogo.status()).isEqualTo(400);
        assertThat(foreignLogo.<String>json("$.detail")).isEqualTo(LOGO_REFUSED)
                .isEqualTo(unknownLogo.<String>json("$.detail"));
        assertThat(foreignLogo.body()).doesNotContain(azulId.toString()).doesNotContain("Casa Azul");
        assertThat(jdbc.queryForObject("select logo_image_id from restaurants where id = ?", UUID.class, casaId))
                .isNull();
    }

    @Test
    void choosingMethodsBeforeThePayMongoSetupExistsSaysSoWithoutBlamingTheRestaurant() {
        Response response = put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, "", "[\"card\"]"));

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.<String>json("$.detail"))
                .isEqualTo("Your PayMongo setup isn't ready yet. Ask QuickDish support to finish it.");
    }

    @Test
    void theDatabaseRefusesAnOpeningWindowTheServiceWouldNeverWrite() {
        String insert = "insert into restaurant_opening_hours (id, restaurant_id, day_of_week, opens_minute, "
                + "closes_minute) values (?, ?, ?, ?, ?)";

        for (int[] row : new int[][] {{0, 660, 840}, {8, 660, 840}, {1, -1, 840}, {1, 660, 660}, {1, 840, 660},
                {1, 1440, 1440}, {1, 660, 1441}}) {
            org.assertj.core.api.Assertions
                    .assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), casaId, row[0], row[1], row[2]))
                    .as("day %d %d-%d", row[0], row[1], row[2])
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        }
        assertThat(jdbc.update(insert, UUID.randomUUID(), casaId, 1, 660, 1440)).isEqualTo(1);
        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), casaId, 1, 660, 1200))
                .as("one day cannot start twice at the same minute")
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void aLogoCanOnlyBeAnImageOfTheSameRestaurantAndReleasingItClearsTheLogo() {
        UUID logo = image(casaId);
        UUID foreign = image(azulId);

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> jdbc.update("update restaurants set logo_image_id = ? where id = ?",
                        foreign, casaId))
                .as("a cross-tenant logo is unrepresentable")
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

        assertThat(jdbc.update("update restaurants set logo_image_id = ? where id = ?", logo, casaId)).isEqualTo(1);
        assertThat(jdbc.update("delete from product_images where id = ?", logo)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select logo_image_id from restaurants where id = ?", UUID.class, casaId))
                .as("deleting the image clears the logo instead of failing").isNull();
    }

    // ------------------------------------------------------------------------------------------------- access

    @Test
    void settingsAreForAdministratorsOnly() {
        for (String path : List.of(SETTINGS, PAUSE, RESUME)) {
            assertThat(send("GET", path, null, null).status()).as("GET %s without a token", path).isEqualTo(401);
        }
        assertThat(get(SETTINGS, casaKitchen).status()).isEqualTo(403);
        assertThat(put(SETTINGS, casaKitchen, settingsBody("Casa Verde", null, "", "null")).status()).isEqualTo(403);
        assertThat(post(PAUSE, casaKitchen, "{}").status()).isEqualTo(403);
        assertThat(post(RESUME, casaKitchen, null).status()).isEqualTo(403);
        assertThat(get(SETTINGS, "not.a.token").status()).isEqualTo(401);
        assertThat(jdbc.queryForObject("select accepting_orders from restaurants where id = ?", Boolean.class,
                casaId)).isTrue();
    }

    @Test
    void oneRestaurantNeverReadsOrChangesAnothersSettings() {
        storeCredentials(casaId, List.of("card", "gcash"));
        UUID casaLogo = image(casaId);
        put(SETTINGS, casaAdmin, settingsBody("Casa Verde Kitchen", casaLogo, hours(1, "11:00", "22:00"),
                "[\"card\"]"));
        post(PAUSE, casaAdmin, "{\"note\":\"Casa Verde is catching up.\"}");

        Response azul = get(SETTINGS, azulAdmin);

        assertThat(azul.<String>json("$.name")).isEqualTo("Casa Azul");
        assertThat((Object) azul.json("$.logoImageId")).isNull();
        assertThat(azul.<List<Object>>json("$.openingHours")).isEmpty();
        assertThat(azul.<List<String>>json("$.paymentMethods.supported")).isEmpty();
        assertThat(azul.<Boolean>json("$.ordering.acceptingOrders")).isTrue();
        assertThat(azul.body()).doesNotContain("Casa Verde").doesNotContain(casaLogo.toString())
                .doesNotContain("catching up");

        put(SETTINGS, azulAdmin, settingsBody("Casa Azul Bar", null, hours(3, "09:00", "17:00"), "null"));

        Response casa = get(SETTINGS, casaAdmin);
        assertThat(casa.<String>json("$.name")).isEqualTo("Casa Verde Kitchen");
        assertThat(casa.<List<Integer>>json("$.openingHours[*].dayOfWeek")).containsExactly(1);
        assertThat(casa.<Boolean>json("$.ordering.acceptingOrders")).isFalse();
        assertThat(count("select count(*) from restaurant_opening_hours where restaurant_id = '%s'".formatted(azulId)))
                .isEqualTo(1);
    }

    // --------------------------------------------------------------------------------------- pause and resume

    @Test
    void pausingIsIdempotentAndKeepsTheFirstTimeButTheLatestMessage() {
        Response first = post(PAUSE, casaAdmin, "{\"note\":\"We're catching up on orders.\"}");
        Response again = post(PAUSE, casaAdmin, "{\"note\":\"Back at 9pm.\"}");

        assertThat(first.status()).as(first.body()).isEqualTo(200);
        assertThat(first.header("Cache-Control")).contains("no-store");
        assertThat(first.<Boolean>json("$.acceptingOrders")).isFalse();
        assertThat(first.<String>json("$.note")).isEqualTo("We're catching up on orders.");
        assertThat(first.<String>json("$.pausedAt")).isNotEmpty();

        assertThat(again.status()).isEqualTo(200);
        assertThat(again.<String>json("$.pausedAt")).isEqualTo(first.<String>json("$.pausedAt"));
        assertThat(again.<String>json("$.note")).isEqualTo("Back at 9pm.");
        assertThat(get(SETTINGS, casaAdmin).<String>json("$.ordering.note")).isEqualTo("Back at 9pm.");
    }

    @Test
    void anEmptyBodyPausesWithTheDefaultMessage() {
        Response noBody = post(PAUSE, casaAdmin, null);

        assertThat(noBody.status()).as(noBody.body()).isEqualTo(200);
        assertThat(noBody.<Boolean>json("$.acceptingOrders")).isFalse();
        assertThat((Object) noBody.json("$.note")).isNull();

        post(RESUME, casaAdmin, null);
        assertThat(post(PAUSE, casaAdmin, "{\"note\":\"   \"}").<Object>json("$.note"))
                .as("a blank note is no note at all").isNull();
    }

    @Test
    void resumingClearsThePauseAndItsMessageAndIsIdempotent() {
        post(PAUSE, casaAdmin, "{\"note\":\"We're catching up on orders.\"}");

        Response resumed = post(RESUME, casaAdmin, null);
        Response again = post(RESUME, casaAdmin, null);

        assertThat(resumed.status()).as(resumed.body()).isEqualTo(200);
        assertThat(resumed.<Boolean>json("$.acceptingOrders")).isTrue();
        assertThat((Object) resumed.json("$.pausedAt")).isNull();
        assertThat((Object) resumed.json("$.note")).isNull();
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.<Boolean>json("$.acceptingOrders")).isTrue();
        assertThat(get(SETTINGS, casaAdmin).<Boolean>json("$.ordering.acceptingOrders")).isTrue();
    }

    @Test
    void aNoteThatIsTooLongOrCarriesControlCharactersIsRefusedAndNothingIsPaused() {
        assertThat(post(PAUSE, casaAdmin, "{\"note\":\"" + "x".repeat(141) + "\"}").status()).isEqualTo(400);
        assertThat(post(PAUSE, casaAdmin, "{\"note\":\"Back\\nsoon\"}").status()).isEqualTo(400);
        assertThat(post(PAUSE, casaAdmin, "{\"nope\":\"Back soon\"}").status()).isEqualTo(400);

        assertThat(get(SETTINGS, casaAdmin).<Boolean>json("$.ordering.acceptingOrders")).isTrue();
        assertThat(post(PAUSE, casaAdmin, "{\"note\":\"" + "x".repeat(140) + "\"}").status()).isEqualTo(200);
    }

    @Test
    void aPausedRestaurantKeepsItsOtherSettingsEditable() {
        post(PAUSE, casaAdmin, "{\"note\":\"We're catching up on orders.\"}");

        Response saved = put(SETTINGS, casaAdmin, settingsBody("Casa Verde Kitchen", null,
                hours(1, "11:00", "22:00"), "null"));

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(saved.<String>json("$.name")).isEqualTo("Casa Verde Kitchen");
        assertThat(saved.<Boolean>json("$.ordering.acceptingOrders"))
                .as("a save can never resume ordering").isFalse();
        assertThat(saved.<String>json("$.ordering.note")).isEqualTo("We're catching up on orders.");
    }

    @Test
    void thePauseAndItsMessageAreNeverWrittenToTheLogsVerbatim(CapturedOutput output) {
        post(PAUSE, casaAdmin, "{\"note\":\"Nanay Lita is on break until 9pm.\"}");
        post(RESUME, casaAdmin, null);

        assertThat(output.getAll()).doesNotContain("Nanay Lita");
        assertThat(output.getAll()).contains("Ordering paused noteLength=");
        assertThat(output.getAll()).contains("Ordering resumed pausedForSeconds=");
    }

    // ------------------------------------------------------------------------------------- tax and BIR

    @Test
    void theTaxIdentityRoundTripsAndAnExplicitNullClearsAFieldItAlreadyHeld() {
        Response saved = put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, "", "null",
                "{\"vatRegistration\":\"NON_VAT\",\"registeredName\":\"Casa Verde Foods Inc.\","
                        + "\"tin\":\"123-456-789-000\",\"businessAddress\":\"12 Mabini St.\","
                        + "\"branchCode\":\"0001\",\"birPermit\":\"Permit 0123-456\","
                        + "\"invoiceSeries\":\"0001-5000\"}"));

        assertThat(saved.status()).isEqualTo(200);
        assertThat(saved.<String>json("$.tax.vatRegistration")).isEqualTo("NON_VAT");
        assertThat(saved.<String>json("$.tax.registeredName")).isEqualTo("Casa Verde Foods Inc.");
        // Stored as digits, printed as the BIR writes it.
        assertThat(saved.<String>json("$.tax.tin")).isEqualTo("123-456-789-000");
        assertThat(saved.<String>json("$.tax.businessAddress")).isEqualTo("12 Mabini St.");
        assertThat(saved.<String>json("$.tax.branchCode")).isEqualTo("0001");
        assertThat(saved.<String>json("$.tax.invoiceSeries")).isEqualTo("0001-5000");
        assertThat(saved.<Boolean>json("$.tax.official")).isTrue();

        // The document replaces, so an explicit null is how a restaurant clears what it entered before.
        Response cleared = put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, "", "null",
                taxBody("Casa Verde Foods Inc.", null, null)));

        assertThat(cleared.<String>json("$.tax.tin")).isNull();
        assertThat(cleared.<String>json("$.tax.birPermit")).isNull();
        assertThat(cleared.<String>json("$.tax.invoiceSeries")).isNull();
        assertThat(cleared.<Boolean>json("$.tax.official")).isFalse();
        assertThat(cleared.<String>json("$.tax.vatRegistration")).isEqualTo("VAT_REGISTERED");
        assertThat(get(SETTINGS, casaAdmin).<String>json("$.tax.registeredName"))
                .isEqualTo("Casa Verde Foods Inc.");
    }

    @Test
    void aRestaurantThatEnteredNoTaxIdentityStillReadsAPopulatedTaxBlock() {
        Response settings = get(SETTINGS, azulAdmin);

        assertThat(settings.status()).isEqualTo(200);
        assertThat(settings.<String>json("$.tax.vatRegistration")).isEqualTo("VAT_REGISTERED");
        // The registered name falls back to the display name, the same fallback a receipt prints, so the
        // document this GET returns is one the replace accepts unchanged.
        assertThat(settings.<String>json("$.tax.registeredName")).isEqualTo("Casa Azul");
        assertThat(settings.<Boolean>json("$.tax.official")).isFalse();
    }

    @Test
    void theTaxBlockOfARestaurantThatEnteredNoRegisteredNameRoundTripsIntoTheReplace() {
        Response read = get(SETTINGS, azulAdmin);

        Response replaced = put(SETTINGS, azulAdmin, settingsBody("Casa Azul", null, "", "null",
                taxBody(read.<String>json("$.tax.registeredName"), null, null)));

        assertThat(replaced.status()).isEqualTo(200);
        assertThat(replaced.<String>json("$.tax.registeredName")).isEqualTo("Casa Azul");
    }

    @Test
    void aRefusedTaxIdentityStoresNothingAndNamesTheRuleRatherThanTheValue() {
        Response refused = put(SETTINGS, casaAdmin, settingsBody("Casa Verde", null, "", "null",
                taxBody("Casa Verde Foods Inc.", "987-654-32", null)));

        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.<String>json("$.type")).isEqualTo("urn:quickdish:problem:tax-settings-invalid");
        // The message names the rule; the TIN the administrator typed is never echoed back.
        assertThat(refused.body()).doesNotContain("987-654-32");
        // Nothing was stored, so the block still reads back the display-name fallback.
        assertThat(get(SETTINGS, casaAdmin).<String>json("$.tax.registeredName")).isEqualTo("Casa Verde");
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private record Response(int status, String body, java.net.http.HttpHeaders headers) {
        String header(String name) {
            return headers.firstValue(name).orElse("");
        }

        <T> T json(String path) {
            return JsonPath.read(body, path);
        }
    }

    /** One opening window as the request spells it. */
    private static String hours(int dayOfWeek, String opensAt, String closesAt) {
        return "{\"dayOfWeek\":%d,\"opensAt\":\"%s\",\"closesAt\":\"%s\"}".formatted(dayOfWeek, opensAt, closesAt);
    }

    private static String everyDay(String opensAt, String closesAt) {
        return java.util.stream.IntStream.rangeClosed(1, 7)
                .mapToObj(day -> hours(day, opensAt, closesAt))
                .collect(java.util.stream.Collectors.joining(","));
    }

    private static String settingsBody(String name, UUID logoImageId, String openingHours, String paymentMethods) {
        return settingsBody(name, logoImageId, openingHours, paymentMethods, taxBody(name, null, null));
    }

    private static String settingsBody(String name, UUID logoImageId, String openingHours, String paymentMethods,
            String tax) {
        return "{\"name\":\"%s\",\"logoImageId\":%s,\"openingHours\":[%s],\"paymentMethods\":%s,\"tax\":%s}"
                .formatted(name, logoImageId == null ? "null" : "\"" + logoImageId + "\"", openingHours,
                        paymentMethods, tax);
    }

    /** The tax block the document now replaces along with everything else. */
    private static String taxBody(String registeredName, String tin, String birPermit) {
        return ("{\"vatRegistration\":\"VAT_REGISTERED\",\"registeredName\":\"%s\",\"tin\":%s,"
                + "\"businessAddress\":null,\"branchCode\":null,\"birPermit\":%s,\"invoiceSeries\":null}")
                .formatted(registeredName, quoted(tin), quoted(birPermit));
    }

    private static String quoted(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private Response get(String path, String token) {
        return send("GET", path, token, null);
    }

    private Response put(String path, String token, String body) {
        return send("PUT", path, token, body);
    }

    private Response post(String path, String token, String body) {
        return send("POST", path, token, body);
    }

    private Response send(String method, String path, String token, String body) {
        HttpRequest.Builder builder =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:%d%s".formatted(port, path)));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        builder.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body(), response.headers());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }

    private UUID image(UUID restaurantId) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into product_images (id, restaurant_id, object_key, content_type, size_bytes) "
                + "values (?, ?, ?, 'image/png', 10)", id, restaurantId,
                "restaurants/%s/products/%s.png".formatted(restaurantId, id));
        return id;
    }

    private void storeCredentials(UUID restaurantId, List<String> methods) {
        credentials.store(new StorePaymentCredentialsCommand(restaurantId, "TEST", SECRET_KEY, "hook_casa123",
                WEBHOOK_SECRET, methods));
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }
}
