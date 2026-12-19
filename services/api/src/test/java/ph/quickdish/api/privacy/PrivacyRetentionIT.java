package ph.quickdish.api.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.PrivacyProgram;

/**
 * The enforcement half of a retention policy, which is the half a policy without it does not have. The job
 * destroys three things and must leave everything else exactly where it is: the purge keeps the transaction and
 * destroys only the identity, because the type, the masked reference, the decision and every centavo are the
 * register a BIR examiner reads to test a claimed deduction.
 *
 * <p>Time is the subject here, so every case states an instant and passes it in rather than waiting: the pass is
 * driven with {@code sweep(now)} and the claims are seeded at chosen submission dates.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class PrivacyRetentionIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    /** A claim submitted on this day is evidence of the 2026 taxable year, anchored to 1 January 2027. */
    private static final Instant SUBMITTED = Instant.parse("2026-12-31T15:00:00Z");
    /** Five years and a day after that anchor, which is past the default period of 1825 days. */
    private static final Instant LONG_AFTER = Instant.parse("2032-01-02T00:00:00Z");

    @Autowired
    private PrivacyRetentionJob job;
    @Autowired
    private PrivacyRetentionService retention;
    @Autowired
    private JdbcTemplate jdbc;

    private UUID casa;
    private UUID azul;
    private int orderSequence;

    @BeforeEach
    void seedTwoRestaurants() {
        jdbc.execute("truncate table restaurants cascade");
        orderSequence = 0;
        casa = restaurant("casa-verde");
        azul = restaurant("casa-azul");
    }

    // --------------------------------------------------------------------------------- what a pass destroys

    @Test
    void theServiceItselfPurgesWithoutTheJobsSafetyNetUnderIt() {
        // The job catches every runtime exception per restaurant so the timer survives a bad tenant, which means a
        // broken purge looks exactly like a pass with nothing to purge. This case calls the service directly, so a
        // failure is a failure.
        UUID claim = claim(casa, "VERIFIED", SUBMITTED);

        PrivacyRetentionService.Purged purged = retention.purge(new TenantId(casa), LONG_AFTER, 100);

        assertThat(purged.claims()).isEqualTo(1);
        assertThat(evidenceHeld(claim)).isFalse();
    }

    @Test
    void aGrantedClaimKeepsItsEvidenceUntilTheYearAfterSubmissionPlusTheRestaurantsPeriod() {
        UUID claim = claim(casa, "VERIFIED", SUBMITTED);

        // Inside the period: the anchor is 1 January 2027 in Manila and five years from it has not run, so the
        // examiner can still ask and nothing is destroyed.
        PrivacyRetentionJob.Swept early = job.sweep(Instant.parse("2031-12-01T00:00:00Z"));

        assertThat(early.claims()).isZero();
        assertThat(evidenceHeld(claim)).isTrue();

        PrivacyRetentionJob.Swept late = job.sweep(LONG_AFTER);

        assertThat(late.claims()).isEqualTo(1);
        assertThat(late.failures()).as("a pass that swallowed every restaurant would otherwise look like a pass "
                + "with nothing to purge").isZero();
        assertThat(evidenceHeld(claim)).isFalse();
    }

    @Test
    void aPurgeDestroysTheIdentityAndKeepsEveryFigureTheRegisterIsRead() {
        UUID claim = claim(casa, "VERIFIED", SUBMITTED);

        job.sweep(LONG_AFTER);

        Map<String, Object> row = jdbc.queryForMap("select * from statutory_claims where id = ?", claim);
        assertThat(row.get("customer_name_ciphertext")).as("the name is gone").isNull();
        assertThat(row.get("customer_name_nonce")).isNull();
        assertThat(row.get("customer_name_key_version")).isNull();
        assertThat(row.get("id_reference_ciphertext")).as("the number is gone").isNull();
        assertThat(row.get("id_reference_nonce")).isNull();
        assertThat(row.get("id_reference_key_version")).isNull();
        assertThat(row.get("evidence_purged_at")).isNotNull();
        assertThat(row.get("evidence_purge_reason")).isEqualTo("RETENTION");
        // Everything the deduction rests on is still exactly there.
        assertThat(row.get("claim_type")).isEqualTo("SENIOR_CITIZEN");
        assertThat(row.get("status")).isEqualTo("VERIFIED");
        assertThat(row.get("id_type")).isEqualTo("SENIOR_ID");
        assertThat(row.get("id_reference_masked")).isEqualTo("••••1234");
        assertThat(row.get("submitted_at")).isNotNull();
    }

    @Test
    void aRefusedClaimGoesAfterNinetyDaysBecauseItIsEvidenceOfNoDeduction() {
        UUID rejected = claim(casa, "REJECTED", SUBMITTED);
        UUID cancelled = claim(casa, "CANCELLED", SUBMITTED);

        PrivacyRetentionJob.Swept early = job.sweep(SUBMITTED.plus(Duration.ofDays(89)));
        assertThat(early.claims()).isZero();

        PrivacyRetentionJob.Swept after = job.sweep(SUBMITTED.plus(Duration.ofDays(
                PrivacyPolicy.UNGRANTED_EVIDENCE_DAYS)));

        assertThat(after.claims()).isEqualTo(2);
        assertThat(evidenceHeld(rejected)).isFalse();
        assertThat(evidenceHeld(cancelled)).isFalse();
    }

    @Test
    void aClaimStillWaitingForADecisionIsNeverPurged() {
        UUID pending = claim(casa, "PENDING", SUBMITTED);

        PrivacyRetentionJob.Swept swept = job.sweep(LONG_AFTER.plus(Duration.ofDays(3_650)));

        assertThat(swept.claims()).as("a claim nobody decided is not evidence of anything yet").isZero();
        assertThat(evidenceHeld(pending)).isTrue();
    }

    @Test
    void eachPurgedClaimLeavesOneSystemAuditRowNamingNoPersonAtAll() {
        UUID claim = claim(casa, "VERIFIED", SUBMITTED);

        job.sweep(LONG_AFTER);

        Map<String, Object> event = jdbc.queryForMap("select * from audit_events where restaurant_id = ?", casa);
        assertThat(event.get("event")).isEqualTo("CLAIM_EVIDENCE_PURGED");
        assertThat(event.get("category")).isEqualTo("PRIVACY");
        assertThat(event.get("source")).as("a timer is not a console").isEqualTo("SYSTEM");
        assertThat(event.get("actor_user_id")).as("a timer is nobody").isNull();
        assertThat(event.get("subject_id")).isEqualTo(claim);
        String details = String.valueOf(event.get("details"));
        assertThat(details).contains("SCHEDULED").contains("VERIFIED")
                .doesNotContain("Lola Maria").doesNotContain("1234567890");
    }

    @Test
    void theStaffChangeTrailIsPurgedByItsOwnPeriodAndWritesNoAuditRow() {
        UUID member = staff(casa);
        changeEvent(casa, member, Instant.parse("2026-01-01T00:00:00Z"));
        changeEvent(casa, member, Instant.parse("2031-12-01T00:00:00Z"));

        PrivacyRetentionJob.Swept swept = job.sweep(LONG_AFTER);

        assertThat(swept.changeEvents()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events where restaurant_id = ?",
                Integer.class, casa)).as("the recent one is inside the three-year default").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from audit_events where restaurant_id = ? "
                        + "and category = 'PRIVACY'", Integer.class, casa))
                .as("a policy outcome over a table is not an act on a subject").isZero();
    }

    // ------------------------------------------------------------------------------- how a pass behaves

    @Test
    void asecondPassOverTheSameDataDestroysNothingMore() {
        claim(casa, "VERIFIED", SUBMITTED);
        PrivacyRetentionJob.Swept first = job.sweep(LONG_AFTER);

        PrivacyRetentionJob.Swept second = job.sweep(LONG_AFTER);

        assertThat(first.claims()).isEqualTo(1);
        assertThat(second.claims()).as("the selection is 'not yet purged', so a repeat is a scan and no write")
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from audit_events where restaurant_id = ?", Integer.class,
                casa)).as("and no second audit row is written for the same destruction").isEqualTo(1);
    }

    @Test
    void onePassPurgesEveryRestaurantAndOneRestaurantsFailureStopsNoOther() {
        UUID casaClaim = claim(casa, "VERIFIED", SUBMITTED);
        UUID azulClaim = claim(azul, "VERIFIED", SUBMITTED);

        PrivacyRetentionJob.Swept swept = job.sweep(LONG_AFTER);

        assertThat(swept.restaurants()).isEqualTo(2);
        assertThat(swept.claims()).isEqualTo(2);
        assertThat(swept.failures()).isZero();
        assertThat(evidenceHeld(casaClaim)).isFalse();
        assertThat(evidenceHeld(azulClaim)).isFalse();
        // Each restaurant's purge is audited against itself, which is what the per-tenant transaction is for.
        assertThat(jdbc.queryForObject("select count(*) from audit_events where restaurant_id = ?", Integer.class,
                casa)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from audit_events where restaurant_id = ?", Integer.class,
                azul)).isEqualTo(1);
    }

    @Test
    void aClosedRestaurantIsNotSweptAtAllAndKeepsWhatItHolds() {
        UUID claim = claim(azul, "VERIFIED", SUBMITTED);
        jdbc.update("update restaurants set active = false where id = ?", azul);

        PrivacyRetentionJob.Swept swept = job.sweep(LONG_AFTER);

        assertThat(swept.restaurants()).as("the loop reads active restaurants").isEqualTo(1);
        assertThat(evidenceHeld(claim)).isTrue();
    }

    @Test
    void aPassIsBoundedPerRestaurantSoYearsOfHistoryTakeSeveralPasses() {
        for (int claim = 0; claim < 3; claim++) {
            claim(casa, "VERIFIED", SUBMITTED.plus(Duration.ofSeconds(claim)));
        }

        // The batch bound is a property; whatever it is, the pass must not leave a claim half-purged, and
        // repeating it must finish the work.
        job.sweep(LONG_AFTER);
        job.sweep(LONG_AFTER);
        job.sweep(LONG_AFTER);

        assertThat(jdbc.queryForObject("select count(*) from statutory_claims where restaurant_id = ? "
                        + "and evidence_purged_at is null", Integer.class, casa)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from statutory_claims where restaurant_id = ? "
                        + "and customer_name_ciphertext is not null", Integer.class, casa)).isZero();
    }

    @Test
    void aLongerPeriodOnOneRestaurantKeepsItsEvidenceWhileAnotherLosesIts() {
        UUID kept = claim(casa, "VERIFIED", SUBMITTED);
        UUID gone = claim(azul, "VERIFIED", SUBMITTED);
        jdbc.update("update restaurants set claim_evidence_retention_days = ? where id = ?",
                PrivacyProgram.MAX_DAYS, casa);

        job.sweep(LONG_AFTER);

        assertThat(evidenceHeld(kept)).as("ten years has not run").isTrue();
        assertThat(evidenceHeld(gone)).as("the default five years has").isFalse();
    }

    @Test
    void nothingAPurgeTouchesBelongsToTheMoneySide() {
        claim(casa, "VERIFIED", SUBMITTED);
        long claims = jdbc.queryForObject("select count(*) from statutory_claims", Long.class);

        job.sweep(LONG_AFTER);

        assertThat(jdbc.queryForObject("select count(*) from statutory_claims", Long.class))
                .as("a purge destroys an identity, never a claim").isEqualTo(claims);
        assertThat(jdbc.queryForObject("select count(*) from audit_events", Long.class))
                .as("audit_events is the first thing an examination reads and is never purged").isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------------ helpers

    private boolean evidenceHeld(UUID claimId) {
        return jdbc.queryForObject("select evidence_purged_at is null from statutory_claims where id = ?",
                Boolean.class, claimId);
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)",
                id, slug + "-" + id);
        return id;
    }

    private UUID staff(UUID tenant) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status)
                values (?, ?, ?, 'Owner', 'hash', array['ADMIN']::text[], 'ACTIVE')
                """, id, tenant, "owner-" + id + "@casa.test");
        return id;
    }

    private void changeEvent(UUID tenant, UUID member, Instant at) {
        jdbc.update("""
                insert into staff_change_events (id, restaurant_id, actor_user_id, subject_user_id, action,
                        previous_roles, new_roles, created_at)
                values (?, ?, ?, ?, 'ROLES_CHANGED', array['KITCHEN'], array['ADMIN','KITCHEN'], ?)
                """, UUID.randomUUID(), tenant, member, member, OffsetDateTime.ofInstant(at, ZoneOffset.UTC));
    }

    /**
     * One claim with its evidence sealed, on an order of its own. The sealed bytes are placeholders: the purge is
     * about whether the six columns are still there, not about what they decrypt to.
     */
    private UUID claim(UUID tenant, String status, Instant submittedAt) {
        UUID id = UUID.randomUUID();
        boolean decided = !status.equals("PENDING");
        jdbc.update("""
                insert into statutory_claims
                  (id, restaurant_id, order_id, claim_type, status, id_type, id_reference_masked,
                   customer_name_key_version, customer_name_nonce, customer_name_ciphertext,
                   id_reference_key_version, id_reference_nonce, id_reference_ciphertext, submitted_at,
                   decided_at, decided_by, rejection_reason)
                values (?, ?, ?, 'SENIOR_CITIZEN', ?, 'SENIOR_ID', '••••1234', 1,
                        decode('000000000000000000000000', 'hex'),
                        decode('0000000000000000000000000000000000', 'hex'), 1,
                        decode('000000000000000000000000', 'hex'),
                        decode('0000000000000000000000000000000000', 'hex'), ?, ?, ?, ?)
                """, id, tenant, order(tenant), status,
                OffsetDateTime.ofInstant(submittedAt, ZoneOffset.UTC),
                decided ? OffsetDateTime.ofInstant(submittedAt, ZoneOffset.UTC) : null,
                decided ? owner(tenant) : null,
                status.equals("REJECTED") ? "The identification card had expired." : null);
        return id;
    }

    /** The order a claim hangs off, with the one table it was sold at. */
    private UUID order(UUID tenant) {
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, ?, sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, tenant, "Table " + orderSequence);
        UUID orderId = UUID.randomUUID();
        jdbc.update("""
                insert into orders (id, restaurant_id, public_id, table_id, table_label, restaurant_name,
                        order_number, order_date, status, version, total_centavos, client_request_id,
                        request_fingerprint, access_token_hash, access_token_key_version, access_token_nonce,
                        access_token_ciphertext)
                values (?, ?, gen_random_uuid(), ?, 'Table 7', 'Casa Verde', ?, date '2026-12-31', 'NEW', 0,
                        50000, ?, ?, sha256(gen_random_uuid()::text::bytea), 1,
                        decode('000000000000000000000000', 'hex'), ?)
                """, orderId, tenant, tableId, orderNumber(), UUID.randomUUID(), new byte[32], new byte[59]);
        return orderId;
    }

    /** A per-restaurant-per-day number, which the orders table requires to be unique. */
    private String orderNumber() {
        return "20261231-" + String.format("%04d", ++orderSequence);
    }

    private UUID owner(UUID tenant) {
        List<UUID> existing = jdbc.queryForList("select id from staff_users where restaurant_id = ? limit 1",
                UUID.class, tenant);
        return existing.isEmpty() ? staff(tenant) : existing.get(0);
    }

}
