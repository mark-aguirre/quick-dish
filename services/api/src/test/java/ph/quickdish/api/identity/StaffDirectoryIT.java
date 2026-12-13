package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * A restaurant's own team over real HTTP: who an administrator can see, invite, re-invite, re-role, remove and
 * bring back, and the two rules that stop a restaurant locking itself out.
 *
 * <p>Mail is delivered by {@code EmailDispatcher} after the commit and off the request thread, so every case that
 * expects a message waits for it rather than assuming it is already there.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
// Every request comes from the loopback address, so the whole class looks like one client to RateLimitFilter;
// RateLimitIT asserts the request budget, and this class asserts the staff rules.
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class StaffDirectoryIT {

    private static final String PASSWORD = "correct horse battery staple";
    private static final String STAFF = "/api/staff/v1/staff";
    private static final String CONSOLE_ORIGIN = "https://app.quickdish.test";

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
    private UUID azulId;
    private StaffUser casaAdmin;
    private StaffUser casaKitchen;
    private String adminToken;
    private String kitchenToken;
    private String azulAdminToken;

    @BeforeEach
    void seedTwoRestaurants() {
        jdbc.execute("truncate table restaurant_provisioning_requests, restaurants cascade");
        // Delivery is asynchronous, so the previous case's mail is drained before this one's is counted.
        waitUntil(() -> dispatcher.queued() == 0);
        mail.clear();
        http = new StaffHttp(port);
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
        casaAdmin = member(casaId, "owner@casa.test", "Ana Reyes", "ADMIN");
        casaKitchen = member(casaId, "cook@casa.test", "Ben Cruz", "KITCHEN");
        StaffUser azulAdmin = member(azulId, "owner@azul.test", "Carmen Lim", "ADMIN");
        adminToken = tokenFor(casaAdmin, casaId);
        kitchenToken = tokenFor(casaKitchen, casaId);
        azulAdminToken = tokenFor(azulAdmin, azulId);
    }

    // --------------------------------------------------------------------------------------------- the list

    @Test
    void theListShowsOnlyThisRestaurantsTeamAndCarriesNoSecret() {
        StaffHttp.Response response = http.get(STAFF, adminToken);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.header("Cache-Control")).contains("no-store");
        assertThat((List<String>) response.json("$.items[*].email"))
                .containsExactlyInAnyOrder("owner@casa.test", "cook@casa.test");
        assertThat((Integer) response.json("$.totalElements")).isEqualTo(2);
        assertThat((Integer) response.json("$.page")).isZero();
        assertThat((Integer) response.json("$.size")).isEqualTo(20);
        assertThat((Integer) response.json("$.totalPages")).isEqualTo(1);
        assertThat((List<String>) response.json("$.items[*].status"))
                .containsOnly("ACTIVE");
        assertThat(response.body()).as("nobody is waiting for a link")
                .contains("\"inviteExpiresAt\":null").doesNotContain("\"inviteExpiresAt\":\"");
        assertNoSecretsIn(response.body());
    }

    @Test
    void aFreshTenantHoldsOnlyItsProvisionedAdministrator() {
        StaffHttp.Response response = http.get(STAFF, azulAdminToken);

        assertThat((List<String>) response.json("$.items[*].email")).containsExactly("owner@azul.test");
        assertThat((Integer) response.json("$.totalElements")).isEqualTo(1);
    }

    @Test
    void aPageOrSizeOutsideItsBoundsIsAClientError() {
        assertThat(http.get(STAFF + "?page=-1", adminToken).status()).isEqualTo(400);
        assertThat(http.get(STAFF + "?size=0", adminToken).status()).isEqualTo(400);
        assertThat(http.get(STAFF + "?size=101", adminToken).status()).isEqualTo(400);
        assertThat(http.get(STAFF + "?size=100", adminToken).status()).isEqualTo(200);
    }

    @Test
    void aMemberOfAnotherRestaurantAndAnIdThatDoesNotExistAnswerTheSame() {
        StaffHttp.Response foreign = http.get(STAFF + "/" + member(azulId, "cook@azul.test", "Dee", "KITCHEN")
                .getId(), adminToken);
        StaffHttp.Response unknown = http.get(STAFF + "/" + UUID.randomUUID(), adminToken);

        assertThat(foreign.status()).isEqualTo(404);
        assertThat(unknown.status()).isEqualTo(404);
        assertThat((String) foreign.json("$.detail")).isEqualTo(unknown.json("$.detail"));
        assertThat(foreign.body()).doesNotContain(azulId.toString());
    }

    // ------------------------------------------------------------------------------------------- inviting

    @Test
    void invitingStoresAWaitingMemberAndMailsOneLinkToTheConfiguredConsole() {
        StaffHttp.Response created = http.post(STAFF, adminToken, invite("new@casa.test", "Dee Santos", "KITCHEN"));

        assertThat(created.status()).isEqualTo(201);
        assertThat(created.header("Cache-Control")).contains("no-store");
        String id = created.json("$.id");
        assertThat(created.header("Location")).isEqualTo(STAFF + "/" + id);
        assertThat((String) created.json("$.status")).isEqualTo("INVITED");
        assertThat((List<String>) created.json("$.roles")).containsExactly("KITCHEN");
        assertThat((String) created.json("$.inviteExpiresAt")).isNotBlank();
        assertThat(http.get(created.header("Location"), adminToken).status()).as("the Location resolves")
                .isEqualTo(200);
        assertThat(jdbc.queryForObject("select password_hash from staff_users where id = ?", String.class,
                UUID.fromString(id))).as("no administrator ever chooses another person's password").isNull();

        EmailMessage message = waitForMail("new@casa.test");
        assertThat(message.kind()).isEqualTo(EmailKind.STAFF_INVITE);
        assertThat(message.subject()).isEqualTo("Set up your QuickDish account for Casa Verde");
        assertThat(message.textBody()).contains(CONSOLE_ORIGIN + "/invite?code=casa-verde&token=");
        assertThat(mail.recent("new@casa.test")).as("one invitation, one mail").hasSize(1);
        assertNoSecretsIn(created.body());
    }

    @Test
    void theEmailIsNormalizedAndMustBeUniqueWithinTheRestaurant() {
        assertThat(http.post(STAFF, adminToken, invite("  Dee@Casa.TEST ", "Dee", "KITCHEN")).status())
                .isEqualTo(201);
        assertThat(jdbc.queryForObject("select email from staff_users where display_name = 'Dee'", String.class))
                .isEqualTo("dee@casa.test");

        StaffHttp.Response again = http.post(STAFF, adminToken, invite("DEE@casa.test", "Dee Again", "KITCHEN"));

        assertThat(again.status()).isEqualTo(409);
        assertThat((String) again.json("$.type")).isEqualTo("urn:quickdish:problem:staff-email-taken");
        assertThat((String) again.json("$.detail")).isEqualTo("Someone with that email is already on your team.");
        assertThat(jdbc.queryForObject("select count(*) from staff_users where restaurant_id = ?", Integer.class,
                casaId)).isEqualTo(3);
        // The same address in another restaurant is somebody else entirely.
        assertThat(http.post(STAFF, azulAdminToken, invite("dee@casa.test", "Dee", "KITCHEN")).status())
                .isEqualTo(201);
    }

    @Test
    void anAddressHeldByADeactivatedMemberSaysToReactivateInstead() {
        String id = http.post(STAFF, adminToken, invite("dee@casa.test", "Dee", "KITCHEN")).json("$.id");
        assertThat(http.post(STAFF + "/" + id + "/deactivate", adminToken, null).status()).isEqualTo(200);

        StaffHttp.Response again = http.post(STAFF, adminToken, invite("dee@casa.test", "Dee", "KITCHEN"));

        assertThat(again.status()).isEqualTo(409);
        assertThat((String) again.json("$.type")).isEqualTo("urn:quickdish:problem:staff-email-taken");
        assertThat((String) again.json("$.detail")).contains("Reactivate it instead.");
    }

    @Test
    void anUnusableEmailNameOrRoleSetIsRefusedWithoutStoringAnyone() {
        assertThat(http.post(STAFF, adminToken, invite("not-an-email", "Dee", "KITCHEN")).status()).isEqualTo(400);
        assertThat(http.post(STAFF, adminToken, invite("dee@casa.test", "   ", "KITCHEN")).status()).isEqualTo(400);
        assertThat(http.post(STAFF, adminToken,
                "{\"email\":\"dee@casa.test\",\"displayName\":\"Dee\",\"roles\":[]}").status()).isEqualTo(400);
        assertThat(http.post(STAFF, adminToken,
                "{\"email\":\"dee@casa.test\",\"displayName\":\"Dee\",\"roles\":[\"OWNER\"]}").status())
                .isEqualTo(400);
        assertThat(http.post(STAFF, adminToken,
                "{\"email\":\"dee@casa.test\",\"displayName\":\"Dee\",\"roles\":[\"KITCHEN\"],\"status\":\"ACTIVE\"}")
                .status()).as("an unknown property is refused rather than ignored").isEqualTo(400);

        assertThat(jdbc.queryForObject("select count(*) from staff_users where restaurant_id = ?", Integer.class,
                casaId)).isEqualTo(2);
        assertThat(mail.all()).isEmpty();
    }

    @Test
    void aResendWithdrawsThePreviousLinkAndMailsAnother() {
        String id = http.post(STAFF, adminToken, invite("dee@casa.test", "Dee", "KITCHEN")).json("$.id");
        waitForMail("dee@casa.test");
        String firstLink = linkOf(mail.last("dee@casa.test").orElseThrow());

        StaffHttp.Response resent = http.post(STAFF + "/" + id + "/invitation", adminToken, null);

        assertThat(resent.status()).isEqualTo(200);
        assertThat((String) resent.json("$.status")).isEqualTo("INVITED");
        waitUntil(() -> mail.recent("dee@casa.test").size() == 2);
        assertThat(linkOf(mail.last("dee@casa.test").orElseThrow())).isNotEqualTo(firstLink);
        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens where user_id = ? "
                        + "and revoked_at is not null", Integer.class, UUID.fromString(id)))
                .as("the older mail stops working").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens where user_id = ? "
                + "and revoked_at is null and consumed_at is null", Integer.class, UUID.fromString(id)))
                .isEqualTo(1);
    }

    @Test
    void aResendIsOnlyForSomeoneStillWaiting() {
        StaffHttp.Response active = http.post(STAFF + "/" + casaKitchen.getId() + "/invitation", adminToken, null);

        assertThat(active.status()).isEqualTo(409);
        assertThat((String) active.json("$.type")).isEqualTo("urn:quickdish:problem:staff-invite-not-pending");

        String id = http.post(STAFF, adminToken, invite("dee@casa.test", "Dee", "KITCHEN")).json("$.id");
        http.post(STAFF + "/" + id + "/deactivate", adminToken, null);
        StaffHttp.Response removed = http.post(STAFF + "/" + id + "/invitation", adminToken, null);

        assertThat(removed.status()).isEqualTo(409);
        assertThat((String) removed.json("$.type"))
                .isEqualTo("urn:quickdish:problem:staff-member-deactivated");
    }

    @Test
    void aMemberOnlyReceivesSoManyInvitationMailsAnHour() {
        String id = http.post(STAFF, adminToken, invite("dee@casa.test", "Dee", "KITCHEN")).json("$.id");
        for (int resend = 1; resend < StaffDirectoryService.MAX_INVITES_PER_HOUR; resend++) {
            assertThat(http.post(STAFF + "/" + id + "/invitation", adminToken, null).status())
                    .as("resend %d", resend).isEqualTo(200);
        }

        StaffHttp.Response refused = http.post(STAFF + "/" + id + "/invitation", adminToken, null);

        assertThat(refused.status()).isEqualTo(429);
        assertThat(Integer.parseInt(refused.header("Retry-After"))).isPositive();
        assertThat((String) refused.json("$.detail")).contains("Try again later.");
    }

    // ---------------------------------------------------------------------------------------------- roles

    @Test
    void rolesAreReplacedAsAWholeSetAndAskingForTheHeldSetChangesNothing() {
        StaffHttp.Response promoted = roles(casaKitchen.getId(), "\"ADMIN\",\"KITCHEN\"");

        assertThat(promoted.status()).isEqualTo(200);
        assertThat((List<String>) promoted.json("$.roles")).containsExactly("ADMIN", "KITCHEN");
        assertThat(jdbc.queryForObject("select array_to_string(roles, ',') from staff_users where id = ?",
                String.class, casaKitchen.getId())).isEqualTo("ADMIN,KITCHEN");

        StaffHttp.Response same = roles(casaKitchen.getId(), "\"KITCHEN\",\"ADMIN\"");

        assertThat(same.status()).isEqualTo(200);
        assertThat((List<String>) same.json("$.roles")).containsExactly("ADMIN", "KITCHEN");
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events where subject_user_id = ? "
                + "and action = 'ROLES_CHANGED'", Integer.class, casaKitchen.getId()))
                .as("a no-op change is not a change").isEqualTo(1);
    }

    @Test
    void anEmptyOrUnknownRoleSetIsAClientError() {
        assertThat(http.send("PUT", STAFF + "/" + casaKitchen.getId() + "/roles", adminToken, "{\"roles\":[]}")
                .status()).isEqualTo(400);
        assertThat(roles(casaKitchen.getId(), "\"OWNER\"").status()).isEqualTo(400);
    }

    @Test
    void nobodyMayDemoteOrDeactivateTheirOwnAccount() {
        StaffHttp.Response demoteSelf = roles(casaAdmin.getId(), "\"KITCHEN\"");
        StaffHttp.Response removeSelf = http.post(STAFF + "/" + casaAdmin.getId() + "/deactivate", adminToken,
                null);

        for (StaffHttp.Response refused : List.of(demoteSelf, removeSelf)) {
            assertThat(refused.status()).isEqualTo(409);
            assertThat((String) refused.json("$.type")).isEqualTo("urn:quickdish:problem:staff-self-change");
            assertThat((String) refused.json("$.detail")).contains("Ask another administrator.");
        }
        assertThat(jdbc.queryForObject("select status || ':' || array_to_string(roles, ',') from staff_users "
                + "where id = ?", String.class, casaAdmin.getId())).isEqualTo("ACTIVE:ADMIN");
        // Keeping the administrator role is not the same as being untouchable: their own password may be reset.
        assertThat(http.post(STAFF + "/" + casaAdmin.getId() + "/password-reset", adminToken, null).status())
                .isEqualTo(200);
    }

    @Test
    void theRestaurantCanNeverBeLeftWithoutAnActiveAdministrator() {
        StaffUser second = member(casaId, "second@casa.test", "Elena Dizon", "ADMIN");
        String secondToken = tokenFor(second, casaId);

        // With two administrators either may demote the other; the one left standing cannot demote themselves.
        assertThat(http.send("PUT", STAFF + "/" + casaAdmin.getId() + "/roles", secondToken,
                "{\"roles\":[\"KITCHEN\"]}").status()).isEqualTo(200);
        assertThat(http.send("PUT", STAFF + "/" + second.getId() + "/roles", secondToken,
                "{\"roles\":[\"KITCHEN\"]}").status()).isEqualTo(409);
        assertThat(http.post(STAFF + "/" + second.getId() + "/deactivate", secondToken, null).status())
                .isEqualTo(409);
        // The demoted administrator can no longer reach the team at all, so they cannot finish the job either.
        assertThat(http.post(STAFF + "/" + second.getId() + "/deactivate",
                tokenFor(reload(casaAdmin), casaId, "KITCHEN"), null).status()).isEqualTo(403);

        assertThat(jdbc.queryForObject("select count(*) from staff_users where restaurant_id = ? "
                        + "and status = 'ACTIVE' and 'ADMIN' = any(roles)", Integer.class, casaId))
                .as("one administrator who can still sign in, whatever was attempted").isEqualTo(1);
    }

    @Test
    void aDeactivatedAdministratorsOwnTokenStopsWorkingOnTheirNextRequest() {
        StaffUser second = member(casaId, "second@casa.test", "Elena Dizon", "ADMIN");
        String secondToken = tokenFor(second, casaId);
        assertThat(http.get(STAFF, adminToken).status()).isEqualTo(200);

        assertThat(http.post(STAFF + "/" + casaAdmin.getId() + "/deactivate", secondToken, null).status())
                .isEqualTo(200);

        StaffHttp.Response afterwards = http.get(STAFF, adminToken);
        assertThat(afterwards.status()).isEqualTo(401);
        assertThat((String) afterwards.json("$.type")).isEqualTo("urn:quickdish:problem:session-ended");
        assertThat(http.get(STAFF, secondToken).status()).as("the administrator who acted is unaffected")
                .isEqualTo(200);
    }

    @Test
    void anInvitedAdministratorDoesNotCountAsTheRestaurantsActiveAdministrator() {
        String invited = http.post(STAFF, adminToken, invite("boss@casa.test", "Boss", "ADMIN")).json("$.id");

        StaffHttp.Response demoteInvited = roles(UUID.fromString(invited), "\"KITCHEN\"");

        assertThat(demoteInvited.status()).as("they cannot sign in yet, so nothing is lost").isEqualTo(200);
        assertThat((List<String>) demoteInvited.json("$.roles")).containsExactly("KITCHEN");
    }

    // ------------------------------------------------------------------- deactivation and reactivation

    @Test
    void deactivationRemovesAccessAndEveryLinkAndIsIdempotent() {
        String id = http.post(STAFF, adminToken, invite("dee@casa.test", "Dee", "KITCHEN")).json("$.id");
        waitForMail("dee@casa.test");

        StaffHttp.Response removed = http.post(STAFF + "/" + id + "/deactivate", adminToken, null);

        assertThat(removed.status()).isEqualTo(200);
        assertThat((String) removed.json("$.status")).isEqualTo("DEACTIVATED");
        assertThat((Object) removed.json("$.inviteExpiresAt")).isNull();
        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens where user_id = ? "
                + "and revoked_at is null and consumed_at is null", Integer.class, UUID.fromString(id)))
                .as("a pending invitation is withdrawn with the account").isZero();

        StaffHttp.Response again = http.post(STAFF + "/" + id + "/deactivate", adminToken, null);
        assertThat(again.status()).isEqualTo(200);
        assertThat((String) again.json("$.status")).isEqualTo("DEACTIVATED");
    }

    @Test
    void reactivatingSomeoneWhoNeverSetAPasswordInvitesThemAgain() {
        String id = http.post(STAFF, adminToken, invite("dee@casa.test", "Dee", "KITCHEN")).json("$.id");
        waitForMail("dee@casa.test");
        http.post(STAFF + "/" + id + "/deactivate", adminToken, null);
        mail.clear();

        StaffHttp.Response back = http.post(STAFF + "/" + id + "/reactivate", adminToken, null);

        assertThat(back.status()).isEqualTo(200);
        assertThat((String) back.json("$.status")).isEqualTo("INVITED");
        assertThat((String) back.json("$.inviteExpiresAt")).isNotBlank();
        assertThat(waitForMail("dee@casa.test").kind()).isEqualTo(EmailKind.STAFF_INVITE);
    }

    @Test
    void reactivatingSomeoneWhoHadAPasswordReturnsThemToActiveWithNoNewMail() {
        http.post(STAFF + "/" + casaKitchen.getId() + "/deactivate", adminToken, null);

        StaffHttp.Response back = http.post(STAFF + "/" + casaKitchen.getId() + "/reactivate", adminToken, null);

        assertThat(back.status()).isEqualTo(200);
        assertThat((String) back.json("$.status")).isEqualTo("ACTIVE");
        assertThat((Object) back.json("$.inviteExpiresAt")).isNull();
        assertThat(mail.all()).as("their own password still works, so there is nothing to send").isEmpty();
        assertThat(login("casa-verde", "cook@casa.test", PASSWORD).status()).isEqualTo(200);

        StaffHttp.Response noop = http.post(STAFF + "/" + casaKitchen.getId() + "/reactivate", adminToken, null);
        assertThat(noop.status()).isEqualTo(200);
        assertThat((String) noop.json("$.status")).isEqualTo("ACTIVE");
    }

    @Test
    void anAdministratorCanMailAColleagueAResetLinkWithoutEndingTheirSessions() {
        String refreshToken = login("casa-verde", "cook@casa.test", PASSWORD).json("$.refreshToken");

        StaffHttp.Response sent = http.post(STAFF + "/" + casaKitchen.getId() + "/password-reset", adminToken,
                null);

        assertThat(sent.status()).isEqualTo(200);
        assertThat(waitForMail("cook@casa.test").kind()).isEqualTo(EmailKind.STAFF_PASSWORD_RESET);
        assertThat(refresh("casa-verde", refreshToken).status())
                .as("this route cannot be used to sign a colleague out").isEqualTo(200);
    }

    @Test
    void aDeactivatedMemberIsReactivatedRatherThanSentAResetLink() {
        http.post(STAFF + "/" + casaKitchen.getId() + "/deactivate", adminToken, null);

        StaffHttp.Response refused = http.post(STAFF + "/" + casaKitchen.getId() + "/password-reset", adminToken,
                null);

        assertThat(refused.status()).isEqualTo(409);
        assertThat((String) refused.json("$.type"))
                .isEqualTo("urn:quickdish:problem:staff-member-deactivated");
        assertThat(mail.all()).isEmpty();
    }

    @Test
    void oneAccountOnlyReceivesSoManyResetMailsAnHour() {
        for (int sent = 0; sent < StaffDirectoryService.MAX_RESETS_PER_HOUR; sent++) {
            assertThat(http.post(STAFF + "/" + casaKitchen.getId() + "/password-reset", adminToken, null).status())
                    .as("mail %d", sent).isEqualTo(200);
        }

        StaffHttp.Response refused = http.post(STAFF + "/" + casaKitchen.getId() + "/password-reset", adminToken,
                null);

        assertThat(refused.status()).isEqualTo(429);
        assertThat(Integer.parseInt(refused.header("Retry-After"))).isPositive();
    }

    // ------------------------------------------------------------------------------- who may call at all

    @Test
    void kitchenStaffGetForbiddenOnEveryRouteAndNoTokenGetsUnauthorized() {
        Map<String, String[]> routes = Map.of(
                "GET " + STAFF, new String[] {"GET", STAFF, null},
                "POST " + STAFF, new String[] {"POST", STAFF, invite("x@casa.test", "X", "KITCHEN")},
                "GET one", new String[] {"GET", STAFF + "/" + casaKitchen.getId(), null},
                "POST invitation", new String[] {"POST", STAFF + "/" + casaKitchen.getId() + "/invitation", null},
                "PUT roles", new String[] {"PUT", STAFF + "/" + casaKitchen.getId() + "/roles",
                        "{\"roles\":[\"KITCHEN\"]}"},
                "POST deactivate", new String[] {"POST", STAFF + "/" + casaKitchen.getId() + "/deactivate", null},
                "POST reactivate", new String[] {"POST", STAFF + "/" + casaKitchen.getId() + "/reactivate", null},
                "POST password-reset", new String[] {"POST", STAFF + "/" + casaKitchen.getId() + "/password-reset",
                        null});

        routes.forEach((name, route) -> {
            StaffHttp.Response forbidden = http.send(route[0], route[1], kitchenToken, route[2]);
            assertThat(forbidden.status()).as("%s with a kitchen token", name).isEqualTo(403);
            assertThat((String) forbidden.json("$.type")).isEqualTo("urn:quickdish:problem:forbidden");

            StaffHttp.Response anonymous = http.send(route[0], route[1], null, route[2]);
            assertThat(anonymous.status()).as("%s with no token", name).isEqualTo(401);
        });
        assertThat(jdbc.queryForObject("select count(*) from staff_users where restaurant_id = ?", Integer.class,
                casaId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events", Integer.class)).isZero();
    }

    @Test
    void twoTenantsNeverSeeOrAddressEachOthersTeam() {
        String azulMember = http.post(STAFF, azulAdminToken, invite("dee@azul.test", "Dee", "KITCHEN"))
                .json("$.id");

        StaffHttp.Response casaList = http.get(STAFF, adminToken);
        assertThat(casaList.body()).doesNotContain("dee@azul.test").doesNotContain(azulId.toString());
        assertThat(http.get(STAFF + "/" + azulMember, adminToken).status()).isEqualTo(404);
        assertThat(http.post(STAFF + "/" + azulMember + "/deactivate", adminToken, null).status()).isEqualTo(404);
        assertThat(http.send("PUT", STAFF + "/" + azulMember + "/roles", adminToken, "{\"roles\":[\"ADMIN\"]}")
                .status()).isEqualTo(404);
        assertThat(http.post(STAFF + "/" + azulMember + "/password-reset", adminToken, null).status())
                .isEqualTo(404);
        assertThat(jdbc.queryForObject("select status from staff_users where id = ?", String.class,
                UUID.fromString(azulMember))).isEqualTo("INVITED");
    }

    // --------------------------------------------------------------------------------- the change log

    @Test
    void everyActionWritesExactlyOneRecordWithTheRightActorAndSubject() {
        String id = http.post(STAFF, adminToken, invite("dee@casa.test", "Dee", "KITCHEN")).json("$.id");
        UUID subject = UUID.fromString(id);
        http.post(STAFF + "/" + id + "/invitation", adminToken, null);
        roles(subject, "\"ADMIN\",\"KITCHEN\"");
        http.post(STAFF + "/" + id + "/deactivate", adminToken, null);
        http.post(STAFF + "/" + id + "/reactivate", adminToken, null);
        http.post(STAFF + "/" + casaKitchen.getId() + "/password-reset", adminToken, null);

        List<Map<String, Object>> records = jdbc.queryForList(
                "select action, actor_user_id, subject_user_id, previous_roles, new_roles "
                        + "from staff_change_events order by created_at, action");

        assertThat(records).extracting(row -> row.get("action"))
                .containsExactlyInAnyOrder("INVITED", "INVITE_RESENT", "ROLES_CHANGED", "DEACTIVATED",
                        "REACTIVATED", "PASSWORD_RESET_SENT");
        assertThat(records).allSatisfy(row ->
                assertThat(row.get("actor_user_id")).as("an administrator made every one of these")
                        .isEqualTo(casaAdmin.getId()));
        assertThat(records).filteredOn(row -> !"PASSWORD_RESET_SENT".equals(row.get("action")))
                .allSatisfy(row -> assertThat(row.get("subject_user_id")).isEqualTo(subject));
        Map<String, Object> roleChange = records.stream()
                .filter(row -> "ROLES_CHANGED".equals(row.get("action"))).findFirst().orElseThrow();
        assertThat(String.valueOf(roleChange.get("previous_roles"))).contains("KITCHEN")
                .doesNotContain("ADMIN");
        assertThat(String.valueOf(roleChange.get("new_roles"))).contains("ADMIN").contains("KITCHEN");
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events where restaurant_id <> ?",
                Integer.class, casaId)).isZero();
    }

    @Test
    void aRefusedChangeWritesNoRecord() {
        http.post(STAFF, adminToken, invite("not-an-email", "Dee", "KITCHEN"));
        roles(casaAdmin.getId(), "\"KITCHEN\"");
        http.post(STAFF + "/" + casaAdmin.getId() + "/deactivate", adminToken, null);
        http.post(STAFF + "/" + UUID.randomUUID() + "/deactivate", adminToken, null);

        assertThat(jdbc.queryForObject("select count(*) from staff_change_events", Integer.class)).isZero();
    }

    // -------------------------------------------------------------------------------- nothing leaks

    @Test
    void noAnswerOrLogLineCarriesAHashATokenADigestOrAnotherRestaurantsId(CapturedOutput output) {
        String id = http.post(STAFF, adminToken, invite("dee@casa.test", "Dee", "KITCHEN")).json("$.id");
        waitForMail("dee@casa.test");
        String token = tokenIn(linkOf(mail.last("dee@casa.test").orElseThrow()));
        List<StaffHttp.Response> answers = List.of(
                http.get(STAFF, adminToken),
                http.get(STAFF + "/" + id, adminToken),
                http.post(STAFF + "/" + id + "/invitation", adminToken, null),
                http.send("PUT", STAFF + "/" + id + "/roles", adminToken, "{\"roles\":[\"ADMIN\"]}"),
                http.post(STAFF + "/" + id + "/deactivate", adminToken, null),
                http.post(STAFF + "/" + id + "/reactivate", adminToken, null));

        for (StaffHttp.Response answer : answers) {
            assertNoSecretsIn(answer.body());
            assertThat(answer.body()).doesNotContain(token).doesNotContain(azulId.toString());
        }
        assertThat(output.getAll()).doesNotContain(token).doesNotContain(PASSWORD)
                .doesNotContain("dee@casa.test");
    }

    // -------------------------------------------------------------------------------------- helpers

    private void assertNoSecretsIn(String body) {
        assertThat(body).doesNotContain("passwordHash").doesNotContain("argon2")
                .doesNotContain("tokenHash").doesNotContain("token")
                .doesNotContain("digest").doesNotContain("restaurantId")
                .doesNotContain(casaId.toString());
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

    private StaffUser reload(StaffUser member) {
        return users.findByIdAndRestaurantId(member.getId(), member.getRestaurantId()).orElseThrow();
    }

    private String tokenFor(StaffUser member, UUID restaurantId) {
        return tokenFor(member, restaurantId, member.getRoles());
    }

    private String tokenFor(StaffUser member, UUID restaurantId, String... roles) {
        return jwt.issue(member.getId(), new TenantId(restaurantId), List.of(roles)).value();
    }

    private static String invite(String email, String displayName, String role) {
        return "{\"email\":\"%s\",\"displayName\":\"%s\",\"roles\":[\"%s\"]}"
                .formatted(email, displayName, role);
    }

    private StaffHttp.Response roles(UUID staffId, String roleJson) {
        return http.send("PUT", STAFF + "/" + staffId + "/roles", adminToken, "{\"roles\":[" + roleJson + "]}");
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

    private EmailMessage waitForMail(String recipient) {
        waitUntil(() -> mail.last(recipient).isPresent());
        return mail.last(recipient).orElseThrow();
    }

    /** The link out of a captured message, which is the only place a plaintext token exists. */
    private static String linkOf(EmailMessage message) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("https?://\\S*[?&]token=[A-Za-z0-9_-]{43}").matcher(message.textBody());
        assertThat(matcher.find()).as("the mail carries a link").isTrue();
        return matcher.group();
    }

    private static String tokenIn(String link) {
        return link.substring(link.indexOf("token=") + "token=".length());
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
