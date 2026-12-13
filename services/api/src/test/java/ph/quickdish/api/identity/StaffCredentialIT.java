package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.mail.CaptureEmailSender;
import ph.quickdish.api.common.mail.EmailDispatcher;
import ph.quickdish.api.common.mail.EmailKind;
import ph.quickdish.api.common.mail.EmailMessage;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.StaffHttp;

/**
 * The three things a person does without a session: accept an invitation, ask for a reset link, and complete
 * one. Every unusable link answers one refusal, and the answer to "is this address on your team?" is the same
 * whatever the truth is.
 *
 * <p>Emails are unique per case because the per-address reset throttle lives as long as the application context.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class StaffCredentialIT {

    private static final String PASSWORD = "correct horse battery staple";
    private static final String CHOSEN = "a brand new passphrase";
    private static final String STAFF = "/api/staff/v1/staff";
    private static final String ACCEPT = "/api/staff/v1/auth/invitation/accept";
    private static final String ASK_RESET = "/api/staff/v1/auth/password-reset";
    private static final String CONFIRM_RESET = "/api/staff/v1/auth/password-reset/confirm";
    private static final String INVALID_INVITE = "urn:quickdish:problem:staff-invitation-invalid";
    private static final String INVALID_RESET = "urn:quickdish:problem:staff-reset-invalid";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StaffUserRepository users;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JwtService jwt;
    @Autowired
    private CaptureEmailSender mail;
    @Autowired
    private EmailDispatcher dispatcher;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casaId;
    private StaffUser casaAdmin;
    private String adminToken;
    private String suffix;

    @BeforeEach
    void seedOneRestaurantWithAnAdministrator() {
        jdbc.execute("truncate table restaurant_provisioning_requests, restaurants cascade");
        waitUntil(() -> dispatcher.queued() == 0);
        mail.clear();
        http = new StaffHttp(port);
        suffix = UUID.randomUUID().toString().substring(0, 8);
        casaId = restaurant("casa-verde", "Casa Verde");
        restaurant("casa-azul", "Casa Azul");
        casaAdmin = member(casaId, "owner-" + suffix + "@casa.test", "Ana Reyes", "ADMIN");
        adminToken = jwt.issue(casaAdmin.getId(), new TenantId(casaId), List.of("ADMIN")).value();
    }

    // -------------------------------------------------------------------------------- accepting an invitation

    @Test
    void acceptingAnInvitationSetsThePasswordActivatesTheMemberAndOpensExactlyTheirOwnAreas() {
        Invited invited = invite("KITCHEN");

        StaffHttp.Response accepted = accept("casa-verde", invited.token(), CHOSEN);

        assertThat(accepted.status()).isEqualTo(204);
        assertThat(accepted.header("Cache-Control")).contains("no-store");
        assertThat(accepted.body()).as("nothing is returned, so no token can be returned").isEmpty();
        assertThat(jdbc.queryForObject("select status from staff_users where id = ?", String.class, invited.id()))
                .isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("select password_hash from staff_users where id = ?", String.class,
                invited.id())).startsWith("{argon2id}$argon2id$");

        StaffHttp.Response session = login("casa-verde", invited.email(), CHOSEN);
        assertThat(session.status()).as("the password they just chose signs them in").isEqualTo(200);
        assertThat((List<String>) session.json("$.profile.roles")).containsExactly("KITCHEN");
        String token = session.json("$.accessToken");
        assertThat(http.get("/api/staff/v1/kitchen/orders", token).status()).isEqualTo(200);
        assertThat(http.get(STAFF, token).status()).as("a cook has no team screen").isEqualTo(403);
    }

    @Test
    void anAcceptedInvitationIsConsumedSoTheSameMailNeverWorksTwice() {
        Invited invited = invite("KITCHEN");
        assertThat(accept("casa-verde", invited.token(), CHOSEN).status()).isEqualTo(204);

        StaffHttp.Response again = accept("casa-verde", invited.token(), "yet another passphrase");

        assertRefusedAsAnInvitation(again);
        assertThat(login("casa-verde", invited.email(), "yet another passphrase").status())
                .as("the second attempt changed nothing").isEqualTo(401);
        assertThat(login("casa-verde", invited.email(), CHOSEN).status()).isEqualTo(200);
    }

    @Test
    void anExpiredAWithdrawnAndAForeignRestaurantsLinkAllAnswerTheSameRefusal() {
        Invited expired = invite("KITCHEN");
        jdbc.update("update staff_credential_tokens set created_at = now() - interval '8 days', "
                + "expires_at = now() - interval '1 day' where user_id = ?", expired.id());
        Invited withdrawn = invite("KITCHEN");
        http.post(STAFF + "/" + withdrawn.id() + "/deactivate", adminToken, null);
        Invited elsewhere = invite("KITCHEN");

        List<StaffHttp.Response> refusals = List.of(
                accept("casa-verde", expired.token(), CHOSEN),
                accept("casa-verde", withdrawn.token(), CHOSEN),
                accept("casa-azul", elsewhere.token(), CHOSEN),
                accept("no-such-restaurant", elsewhere.token(), CHOSEN),
                accept("casa-verde", "B".repeat(43), CHOSEN));

        for (StaffHttp.Response refusal : refusals) {
            assertRefusedAsAnInvitation(refusal);
        }
        assertThat(refusals.stream().map(StaffCredentialIT::withoutCorrelationId).distinct().toList())
                .as("one body for every reason, so nothing says which applied").hasSize(1);
        assertThat(jdbc.queryForObject("select status from staff_users where id = ?", String.class,
                elsewhere.id())).as("the link that was shown to the wrong restaurant still works")
                .isEqualTo("INVITED");
        assertThat(accept("casa-verde", elsewhere.token(), CHOSEN).status()).isEqualTo(204);
    }

    @Test
    void aMalformedTokenIsRefusedByShapeBeforeAnyDatabaseWork() {
        for (String malformed : List.of("", "short", "A".repeat(42), "A".repeat(44), "A".repeat(42) + "=")) {
            StaffHttp.Response refused = http.post(ACCEPT, null,
                    "{\"restaurantSlug\":\"casa-verde\",\"token\":\"%s\",\"password\":\"%s\"}"
                            .formatted(malformed, CHOSEN));

            assertThat(refused.status()).as("token of length %d", malformed.length()).isEqualTo(400);
        }
    }

    @Test
    void aResetTokenPresentedToTheInvitationRouteIsRefusedAndTheOtherWayRound() {
        Invited invited = invite("KITCHEN");
        http.post(STAFF + "/" + casaAdmin.getId() + "/password-reset", adminToken, null);
        String resetToken = tokenIn(linkOf(waitForMail(casaAdmin.getEmail())));

        assertRefusedAsAnInvitation(accept("casa-verde", resetToken, CHOSEN));
        assertRefusedAsAReset(confirmReset("casa-verde", invited.token(), CHOSEN));

        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens where consumed_at is not null",
                Integer.class)).as("neither link was spent").isZero();
        assertThat(accept("casa-verde", invited.token(), CHOSEN).status()).isEqualTo(204);
        assertThat(confirmReset("casa-verde", resetToken, "the owners new passphrase").status()).isEqualTo(204);
    }

    @Test
    void aPasswordThatDoesNotMeetThePolicyLeavesTheLinkUsable() {
        Invited invited = invite("KITCHEN");

        StaffHttp.Response tooShort = http.post(ACCEPT, null,
                "{\"restaurantSlug\":\"casa-verde\",\"token\":\"%s\",\"password\":\"%s\"}"
                        .formatted(invited.token(), "01234567890"));

        assertThat(tooShort.status()).isEqualTo(400);
        assertThat(tooShort.body()).doesNotContain("01234567890");
        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens where user_id = ? "
                + "and consumed_at is null and revoked_at is null", Integer.class, invited.id()))
                .as("the link is not spent on a refused password").isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from staff_users where id = ?", String.class, invited.id()))
                .isEqualTo("INVITED");

        assertThat(accept("casa-verde", invited.token(), CHOSEN).status()).isEqualTo(204);
    }

    @Test
    void twoPeopleAcceptingOneLinkAtOnceProduceExactlyOneSuccess() throws Exception {
        Invited invited = invite("KITCHEN");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<StaffHttp.Response>> attempts = new ArrayList<>();
            for (int thread = 0; thread < 2; thread++) {
                String password = CHOSEN + " " + thread;
                Callable<StaffHttp.Response> call = () -> {
                    ready.countDown();
                    go.await();
                    return accept("casa-verde", invited.token(), password);
                };
                attempts.add(pool.submit(call));
            }
            ready.await();
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<StaffHttp.Response> attempt : attempts) {
                statuses.add(attempt.get().status());
            }

            assertThat(statuses).containsExactlyInAnyOrder(204, 401);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens where user_id = ? "
                + "and consumed_at is not null", Integer.class, invited.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events where subject_user_id = ? "
                + "and action = 'INVITE_ACCEPTED'", Integer.class, invited.id())).isEqualTo(1);
    }

    @Test
    void acceptingRecordsTheMemberAsTheirOwnActorAndEndsAnyEarlierSession() {
        Invited invited = invite("KITCHEN");

        accept("casa-verde", invited.token(), CHOSEN);

        assertThat(jdbc.queryForMap("select actor_user_id, subject_user_id, action from staff_change_events "
                + "where subject_user_id = ? and action = 'INVITE_ACCEPTED'", invited.id()))
                .containsEntry("actor_user_id", null)
                .containsEntry("subject_user_id", invited.id());
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens where user_id = ? "
                + "and revoked_at is null", Integer.class, invited.id())).isZero();
    }

    // ------------------------------------------------------------------------------ asking for a reset link

    @Test
    void everyResetRequestIsAcceptedAndOnlyARealActiveAccountIsMailed() {
        StaffUser cook = member(casaId, "cook-" + suffix + "@casa.test", "Ben Cruz", "KITCHEN");
        StaffUser removed = member(casaId, "gone-" + suffix + "@casa.test", "Dee Santos", "KITCHEN");
        http.post(STAFF + "/" + removed.getId() + "/deactivate", adminToken, null);

        List<StaffHttp.Response> answers = List.of(
                askReset("casa-verde", cook.getEmail()),
                askReset("casa-verde", "nobody-" + suffix + "@casa.test"),
                askReset("no-such-restaurant", cook.getEmail()),
                askReset("casa-verde", removed.getEmail()));

        for (StaffHttp.Response answer : answers) {
            assertThat(answer.status()).isEqualTo(202);
            assertThat(answer.body()).as("nothing in the answer depends on what exists").isEmpty();
            assertThat(answer.header("Cache-Control")).contains("no-store");
        }
        assertThat(waitForMail(cook.getEmail()).kind()).isEqualTo(EmailKind.STAFF_PASSWORD_RESET);
        waitUntil(() -> dispatcher.queued() == 0);
        assertThat(mail.all()).as("only the one account that exists and may sign in").hasSize(1);
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events where action = "
                + "'PASSWORD_RESET_REQUESTED'", Integer.class)).isEqualTo(1);
    }

    @Test
    void oneAccountIsOnlyMailedSoManyResetLinksAnHourAndTheAnswerNeverSaysSo() {
        StaffUser cook = member(casaId, "cook-" + suffix + "@casa.test", "Ben Cruz", "KITCHEN");
        for (int request = 0; request < StaffCredentialService.MAX_RESETS_PER_HOUR; request++) {
            assertThat(askReset("casa-verde", cook.getEmail()).status()).isEqualTo(202);
        }
        waitUntil(() -> mail.recent(cook.getEmail()).size() == StaffCredentialService.MAX_RESETS_PER_HOUR);

        StaffHttp.Response overTheCap = askReset("casa-verde", cook.getEmail());

        assertThat(overTheCap.status()).as("the cap is invisible from outside").isEqualTo(202);
        waitUntil(() -> dispatcher.queued() == 0);
        assertThat(mail.recent(cook.getEmail())).hasSize(StaffCredentialService.MAX_RESETS_PER_HOUR);
    }

    @Test
    void theSixthRequestFromOneAddressForOneAccountIsRefusedWithARetryAfter() {
        StaffUser cook = member(casaId, "cook-" + suffix + "@casa.test", "Ben Cruz", "KITCHEN");
        for (int request = 0; request < 5; request++) {
            assertThat(askReset("casa-verde", cook.getEmail()).status()).as("request %d", request).isEqualTo(202);
        }

        StaffHttp.Response refused = askReset("casa-verde", cook.getEmail());

        assertThat(refused.status()).isEqualTo(429);
        assertThat((String) refused.json("$.type")).isEqualTo("urn:quickdish:problem:too-many-requests");
        assertThat(Integer.parseInt(refused.header("Retry-After"))).isBetween(1, 3601);
        assertThat(askReset("casa-verde", "someone-else-" + suffix + "@casa.test").status())
                .as("another address is a different budget").isEqualTo(202);
    }

    @Test
    void aMalformedResetRequestIsAClientErrorAndNeverMailsAnyone() {
        assertThat(http.post(ASK_RESET, null, "{not json").status()).isEqualTo(400);
        assertThat(http.post(ASK_RESET, null, "{\"restaurantSlug\":\"casa-verde\"}").status()).isEqualTo(400);
        assertThat(http.post(ASK_RESET, null, "{\"restaurantSlug\":\"casa-verde\",\"email\":\"a@b.test\","
                + "\"extra\":true}").status()).isEqualTo(400);
        assertThat(http.post(ASK_RESET, null, "{\"restaurantSlug\":\"casa-verde\",\"email\":\"" + "a".repeat(301)
                + "\"}").status()).isEqualTo(400);

        assertThat(mail.all()).isEmpty();
    }

    // --------------------------------------------------------------------------------- completing a reset

    @Test
    void completingAResetChangesThePasswordAndEndsEverySessionOfThatAccountOnly() {
        StaffUser cook = member(casaId, "cook-" + suffix + "@casa.test", "Ben Cruz", "KITCHEN");
        String cookSession = login("casa-verde", cook.getEmail(), PASSWORD).json("$.refreshToken");
        String otherCookSession = login("casa-verde", cook.getEmail(), PASSWORD).json("$.refreshToken");
        String adminSession = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.refreshToken");
        askReset("casa-verde", cook.getEmail());
        String resetToken = tokenIn(linkOf(waitForMail(cook.getEmail())));

        StaffHttp.Response done = confirmReset("casa-verde", resetToken, CHOSEN);

        assertThat(done.status()).isEqualTo(204);
        assertThat(done.body()).isEmpty();
        assertThat(refresh("casa-verde", cookSession).status()).as("every earlier session is over")
                .isEqualTo(401);
        assertThat(refresh("casa-verde", otherCookSession).status()).as("every family, not just the newest")
                .isEqualTo(401);
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens where user_id = ? "
                + "and revoked_at is null", Integer.class, cook.getId()))
                .as("nothing of theirs survives the change").isZero();
        assertThat(refresh("casa-verde", adminSession).status()).as("a colleague's session is untouched")
                .isEqualTo(200);
        assertThat(login("casa-verde", cook.getEmail(), PASSWORD).status())
                .as("the old password is gone").isEqualTo(401);
        assertThat(login("casa-verde", cook.getEmail(), CHOSEN).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events where subject_user_id = ? "
                + "and action = 'PASSWORD_RESET_COMPLETED'", Integer.class, cook.getId())).isEqualTo(1);
    }

    @Test
    void aMemberStillWaitingForAnInvitationMayCompleteAResetAndBecomesActive() {
        Invited invited = invite("KITCHEN");
        askReset("casa-verde", invited.email());
        // The invitation was captured first, so the reset is the newer of this address's two messages.
        waitUntil(() -> mail.recent(invited.email()).size() == 2);
        EmailMessage reset = mail.last(invited.email()).orElseThrow();
        assertThat(reset.kind()).isEqualTo(EmailKind.STAFF_PASSWORD_RESET);
        String resetToken = tokenIn(linkOf(reset));

        assertThat(confirmReset("casa-verde", resetToken, CHOSEN).status()).isEqualTo(204);

        assertThat(jdbc.queryForObject("select status from staff_users where id = ?", String.class, invited.id()))
                .isEqualTo("ACTIVE");
        assertThat(login("casa-verde", invited.email(), CHOSEN).status()).isEqualTo(200);
        assertRefusedAsAnInvitation(accept("casa-verde", invited.token(), "one more passphrase"));
    }

    @Test
    void aResetLinkIsSingleUseAndStopsEveryOtherLiveLinkOfThatMember() {
        StaffUser cook = member(casaId, "cook-" + suffix + "@casa.test", "Ben Cruz", "KITCHEN");
        askReset("casa-verde", cook.getEmail());
        String first = tokenIn(linkOf(waitForMail(cook.getEmail())));
        http.post(STAFF + "/" + cook.getId() + "/password-reset", adminToken, null);
        waitUntil(() -> mail.recent(cook.getEmail()).size() == 2);
        String second = tokenIn(linkOf(mail.last(cook.getEmail()).orElseThrow()));

        assertThat(first).isNotEqualTo(second);
        assertRefusedAsAReset(confirmReset("casa-verde", first, CHOSEN));
        assertThat(confirmReset("casa-verde", second, CHOSEN).status()).isEqualTo(204);
        assertRefusedAsAReset(confirmReset("casa-verde", second, "yet another passphrase"));
    }

    @Test
    void aDeactivatedMemberCannotUseAResetLinkToComeBack() {
        StaffUser cook = member(casaId, "cook-" + suffix + "@casa.test", "Ben Cruz", "KITCHEN");
        askReset("casa-verde", cook.getEmail());
        String resetToken = tokenIn(linkOf(waitForMail(cook.getEmail())));
        http.post(STAFF + "/" + cook.getId() + "/deactivate", adminToken, null);

        assertRefusedAsAReset(confirmReset("casa-verde", resetToken, CHOSEN));

        assertThat(jdbc.queryForObject("select status from staff_users where id = ?", String.class, cook.getId()))
                .isEqualTo("DEACTIVATED");
        assertThat(login("casa-verde", cook.getEmail(), CHOSEN).status()).isEqualTo(401);
    }

    @Test
    void noAnswerOrLogLineEverCarriesACredentialTokenOrAPassword(CapturedOutput output) {
        Invited invited = invite("KITCHEN");
        askReset("casa-verde", casaAdmin.getEmail());
        String resetToken = tokenIn(linkOf(waitForMail(casaAdmin.getEmail())));
        List<StaffHttp.Response> answers = List.of(
                accept("casa-verde", invited.token(), "short"),
                accept("casa-azul", invited.token(), CHOSEN),
                accept("casa-verde", invited.token(), CHOSEN),
                confirmReset("casa-verde", resetToken, CHOSEN),
                confirmReset("casa-verde", resetToken, CHOSEN));

        for (StaffHttp.Response answer : answers) {
            assertThat(answer.body()).doesNotContain(invited.token()).doesNotContain(resetToken)
                    .doesNotContain(CHOSEN);
        }
        assertThat(output.getAll()).doesNotContain(invited.token()).doesNotContain(resetToken)
                .doesNotContain(CHOSEN).doesNotContain(PASSWORD);
        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens where "
                + "encode(token_hash, 'escape') like '%' || ? || '%'", Integer.class, resetToken))
                .as("only the digest is stored").isZero();
    }

    // -------------------------------------------------------------------------------------------- helpers

    /** An invited member with the plaintext token out of their mail. */
    private record Invited(UUID id, String email, String token) {
    }

    private Invited invite(String role) {
        String email = "invited-" + suffix + "-" + UUID.randomUUID().toString().substring(0, 4) + "@casa.test";
        StaffHttp.Response created = http.post(STAFF, adminToken,
                "{\"email\":\"%s\",\"displayName\":\"Invited Person\",\"roles\":[\"%s\"]}".formatted(email, role));
        assertThat(created.status()).isEqualTo(201);
        return new Invited(UUID.fromString(created.json("$.id")), email,
                tokenIn(linkOf(waitForMail(email))));
    }

    private void assertRefusedAsAnInvitation(StaffHttp.Response response) {
        assertThat(response.status()).isEqualTo(401);
        assertThat(response.header("Content-Type")).startsWith("application/problem+json");
        assertThat((String) response.json("$.type")).isEqualTo(INVALID_INVITE);
        assertThat((String) response.json("$.detail"))
                .isEqualTo("This invitation link is invalid or has expired. Ask an administrator to send a new one.");
    }

    private void assertRefusedAsAReset(StaffHttp.Response response) {
        assertThat(response.status()).isEqualTo(401);
        assertThat((String) response.json("$.type")).isEqualTo(INVALID_RESET);
        assertThat((String) response.json("$.detail"))
                .isEqualTo("This reset link is invalid or has expired. Ask for a new one.");
    }

    private StaffHttp.Response accept(String slug, String token, String password) {
        return http.post(ACCEPT, null, "{\"restaurantSlug\":\"%s\",\"token\":\"%s\",\"password\":\"%s\"}"
                .formatted(slug, token, password));
    }

    private StaffHttp.Response askReset(String slug, String email) {
        return http.post(ASK_RESET, null, "{\"restaurantSlug\":\"%s\",\"email\":\"%s\"}".formatted(slug, email));
    }

    private StaffHttp.Response confirmReset(String slug, String token, String password) {
        return http.post(CONFIRM_RESET, null, "{\"restaurantSlug\":\"%s\",\"token\":\"%s\",\"password\":\"%s\"}"
                .formatted(slug, token, password));
    }

    private StaffHttp.Response login(String slug, String email, String password) {
        return http.post("/api/staff/v1/auth/login", null,
                "{\"restaurantSlug\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}"
                        .formatted(slug, email, password));
    }

    private StaffHttp.Response refresh(String slug, String refreshToken) {
        return http.post("/api/staff/v1/auth/refresh", null,
                "{\"restaurantSlug\":\"%s\",\"refreshToken\":\"%s\"}".formatted(slug, refreshToken));
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private StaffUser member(UUID restaurantId, String email, String displayName, String... roles) {
        return users.save(StaffUser.create(new TenantId(restaurantId), email, displayName,
                passwordEncoder.encode(PASSWORD), roles));
    }

    private EmailMessage waitForMail(String recipient) {
        waitUntil(() -> mail.last(recipient).isPresent());
        return mail.last(recipient).orElseThrow();
    }

    private static String linkOf(EmailMessage message) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("https?://\\S*[?&]token=[A-Za-z0-9_-]{43}").matcher(message.textBody());
        assertThat(matcher.find()).as("the mail carries a link").isTrue();
        return matcher.group();
    }

    private static String tokenIn(String link) {
        return link.substring(link.indexOf("token=") + "token=".length());
    }

    /** One problem document with its per-request correlation id removed, so two refusals can be compared. */
    private static String withoutCorrelationId(StaffHttp.Response response) {
        return response.body().replaceAll("\"requestId\":\"[^\"]*\"", "\"requestId\":\"<id>\"");
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (Instant.now().isBefore(deadline)) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("The expected state was not reached within ten seconds");
    }
}
