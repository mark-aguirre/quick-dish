package ph.quickdish.api.privacy;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The data-subject register over HTTP: intake, the state machine's refusals, the contact stored as a mask, the
 * notice, and tenant isolation. Every read here returns timestamps the driver will not hand back as an
 * {@code Instant}, so these cases are also what prove the register can be read at all.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class DataSubjectRequestIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final String REQUESTS = "/api/staff/v1/privacy/requests";

    @Autowired
    private JwtService jwt;
    @Autowired
    private JdbcTemplate jdbc;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID azul;
    private String admin;
    private String manager;
    private String azulAdmin;

    @BeforeEach
    void seedTwoRestaurants() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = restaurant("casa-verde");
        azul = restaurant("casa-azul");
        admin = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("ADMIN"));
        manager = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("MANAGER"));
        azulAdmin = StaffTestTokens.issueFor(jwt, jdbc, azul, List.of("ADMIN"));
    }

    @Test
    void aRequestIsRecordedWithItsDueDateAndItsContactOnlyAsAMask() {
        Response created = intake(admin, "ACCESS", "maria.santos@example.test");

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(created.<String>json("$.state")).isEqualTo("RECEIVED");
        assertThat(created.<String>json("$.requestKind")).isEqualTo("ACCESS");
        assertThat(created.<String>json("$.subjectKind")).isEqualTo("DINER");
        assertThat(created.<String>json("$.receivedAt")).as("a register with no dates proves nothing").isNotBlank();
        assertThat(created.<String>json("$.dueAt")).isNotBlank();
        assertThat(created.body()).as("the contact is stored sealed and read back only as a mask")
                .doesNotContain("maria.santos@example.test");
        assertThat(created.<String>json("$.requesterContactMasked")).contains("example.test").doesNotContain(
                "maria.santos");
    }

    @Test
    void theRegisterListsTheRestaurantsOwnRequestsAndNobodyElsesAtAll() {
        intake(admin, "ACCESS", "maria.santos@example.test");
        intake(azulAdmin, "ACCESS", "jose.rizal@example.test");

        Response casaPage = http.get(REQUESTS + "?page=0&size=20", admin);
        Response azulPage = http.get(REQUESTS + "?page=0&size=20", azulAdmin);

        assertThat(casaPage.status()).as(casaPage.body()).isEqualTo(200);
        assertThat(casaPage.<List<Object>>json("$.items")).hasSize(1);
        assertThat(azulPage.<List<Object>>json("$.items")).hasSize(1);
        assertThat(casaPage.<String>json("$.items[0].id")).isNotEqualTo(azulPage.<String>json("$.items[0].id"));
        String casaRequest = casaPage.json("$.items[0].id");
        assertThat(http.get(REQUESTS + "/" + casaRequest, azulAdmin).status())
                .as("another restaurant's request and an unknown id look exactly alike").isEqualTo(404);
    }

    @Test
    void aFulfilmentWithNoVerificationBehindItIsRefused() {
        String request = intake(admin, "ACCESS", "maria.santos@example.test").json("$.id");

        Response fulfilled = http.post(REQUESTS + "/" + request + "/fulfilment", admin, """
                {"clientRequestId":"%s","action":"DINER_ACCESS_PACK"}""".formatted(UUID.randomUUID()));

        assertThat(fulfilled.status()).as(fulfilled.body()).isEqualTo(409);
        assertThat(http.get(REQUESTS + "/" + request, admin).<String>json("$.state")).isEqualTo("RECEIVED");
    }

    @Test
    void aVerificationMovesTheRequestAndIsRecordedWithHowThePersonWasChecked() {
        String request = intake(admin, "ACCESS", "maria.santos@example.test").json("$.id");

        Response verified = http.post(REQUESTS + "/" + request + "/identity", admin, """
                {"verificationMethod":"ID_PRESENTED","note":"Senior citizen card checked at the counter."}""");

        assertThat(verified.status()).as(verified.body()).isEqualTo(200);
        assertThat(verified.<String>json("$.state")).isEqualTo("IDENTITY_VERIFIED");
        Response detail = http.get(REQUESTS + "/" + request, admin);
        assertThat(detail.<String>json("$.verificationMethod")).isEqualTo("ID_PRESENTED");
        assertThat(detail.<String>json("$.verifiedAt")).as("a verification with no account of how is not one")
                .isNotBlank();
        assertThat(detail.<String>json("$.verifiedBy")).isNotBlank();
    }

    @Test
    void aClosedRequestIsTerminalAndTakesNoFurtherAct() {
        String request = intake(admin, "ACCESS", "maria.santos@example.test").json("$.id");
        Response closed = http.post(REQUESTS + "/" + request + "/closure", admin, """
                {"outcome":"REFUSED","reasonCode":"IDENTITY_UNVERIFIED","note":"Nobody came back with a card."}""");
        assertThat(closed.status()).as(closed.body()).isEqualTo(200);

        Response again = http.post(REQUESTS + "/" + request + "/identity", admin, """
                {"verificationMethod":"ID_PRESENTED","note":"Too late."}""");

        assertThat(again.status()).isEqualTo(409);
        assertThat(http.get(REQUESTS + "/" + request, admin).<String>json("$.state")).as("a refusal is its own terminal state").isEqualTo("REFUSED");
        assertThat(http.get(REQUESTS + "/" + request, admin).<String>json("$.reasonCode"))
                .isEqualTo("IDENTITY_UNVERIFIED");
    }

    @Test
    void onlyTheOwnerHandlesTheRegisterAndOnlyTheOwnerPublishesTheNotice() {
        assertThat(http.get(REQUESTS, manager).status())
                .as("the register names people and is the owner's work").isEqualTo(403);
        assertThat(http.get("/api/staff/v1/privacy/notice", manager).status()).isEqualTo(403);
        assertThat(http.post("/api/staff/v1/privacy/notice/publish", manager, "{}").status()).isEqualTo(403);
    }

    @Test
    void theNoticeIsRenderedWithTheRestaurantsOwnNameAndRetentionPeriod() {
        Response notice = http.get("/api/staff/v1/privacy/notice", admin);

        assertThat(notice.status()).as(notice.body()).isEqualTo(200);
        assertThat(notice.<String>json("$.noticeVersion")).isNotBlank();
        assertThat(notice.<String>json("$.controllerName")).isEqualTo("Casa Verde");
        assertThat(notice.<Integer>json("$.retentionYears")).isEqualTo(5);
        assertThat(notice.body()).contains("Casa Verde");
    }

    @Test
    void aRequestKeyAlreadyUsedAnswersWithTheRequestItAlreadyCreated() {
        UUID key = UUID.randomUUID();
        Response first = intake(admin, "ACCESS", "maria.santos@example.test", key);

        Response replay = intake(admin, "ACCESS", "maria.santos@example.test", key);

        assertThat(first.status()).isEqualTo(201);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.<String>json("$.id")).isEqualTo(first.json("$.id"));
        assertThat(jdbc.queryForObject("select count(*) from data_subject_requests where restaurant_id = ?",
                Integer.class, casa)).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------- helpers

    private Response intake(String token, String kind, String contact) {
        return intake(token, kind, contact, UUID.randomUUID());
    }

    private Response intake(String token, String kind, String contact, UUID key) {
        return http.post(REQUESTS, token, """
                {"clientRequestId":"%s","subjectKind":"DINER","requestKind":"%s","channel":"IN_PERSON",
                 "requesterName":"Maria Santos","requesterContact":"%s"}"""
                .formatted(key, kind, contact));
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)",
                id, slug + "-" + id);
        return id;
    }
}
