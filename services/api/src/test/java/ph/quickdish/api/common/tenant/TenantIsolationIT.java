package ph.quickdish.api.common.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.identity.StaffUser;
import ph.quickdish.api.identity.StaffUserRepository;
import ph.quickdish.api.tenant.Restaurant;
import ph.quickdish.api.tenant.RestaurantRepository;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class TenantIsolationIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private RestaurantRepository restaurants;

    @Autowired
    private StaffUserRepository staffUsers;

    @Autowired
    private JdbcTemplate jdbc;

    private Restaurant restaurantA;
    private Restaurant restaurantB;

    @BeforeEach
    void seedTwoRestaurants() {
        jdbc.execute("truncate table staff_refresh_tokens, staff_users, restaurants cascade");
        restaurantA = restaurants.save(Restaurant.create("Casa-A", "Casa A"));
        restaurantB = restaurants.save(Restaurant.create("casa-b", "Casa B"));
    }

    private StaffUser staff(Restaurant restaurant, String email) {
        return staffUsers.save(StaffUser.create(
                restaurant.tenantId(), email, "Staff", "{argon2id}hash", new String[] {"ADMIN"}));
    }

    @Test
    void tenantACannotLoadTenantBRowById() {
        StaffUser ownRow = staff(restaurantA, "owner@a.test");
        StaffUser foreignRow = staff(restaurantB, "owner@b.test");

        Optional<StaffUser> foreign = TenantContext.runAs(restaurantA.tenantId(),
                () -> staffUsers.findByIdAndRestaurantId(foreignRow.getId(), TenantContext.requireTenantId().value()));
        Optional<StaffUser> own = TenantContext.runAs(restaurantA.tenantId(),
                () -> staffUsers.findByIdAndRestaurantId(ownRow.getId(), TenantContext.requireTenantId().value()));

        assertThat(foreign).isEmpty();
        assertThat(own).get().extracting(StaffUser::getEmail).isEqualTo("owner@a.test");
    }

    @Test
    void currentTenantLookupIsScopedToTheBoundTenant() {
        StaffUser foreignRow = staff(restaurantB, "owner@b.test");
        StaffUser ownRow = staff(restaurantA, "owner@a.test");

        assertThat(TenantContext.runAs(restaurantA.tenantId(),
                () -> staffUsers.findByIdInCurrentTenant(foreignRow.getId()))).isEmpty();
        assertThat(TenantContext.runAs(restaurantA.tenantId(),
                () -> staffUsers.findByIdInCurrentTenant(ownRow.getId()))).isPresent();
    }

    @Test
    void currentTenantLookupFailsClosedWithoutTenantContext() {
        StaffUser row = staff(restaurantA, "owner@a.test");

        assertThatThrownBy(() -> staffUsers.findByIdInCurrentTenant(row.getId()))
                .isInstanceOf(TenantContext.MissingTenantException.class);
    }

    @Test
    void emailLookupIsScopedAndCaseInsensitive() {
        staff(restaurantA, "Cook@Example.test");
        staff(restaurantB, "cook@example.test");

        Optional<StaffUser> found = staffUsers.findByRestaurantIdAndEmail(
                restaurantA.getId(), StaffUser.normalizeEmail("  COOK@example.TEST "));

        assertThat(found).isPresent();
        assertThat(found.get().getRestaurantId()).isEqualTo(restaurantA.getId());
    }

    @Test
    void restaurantSlugIsNormalizedAndGloballyUnique() {
        assertThat(restaurantA.getSlug()).isEqualTo("casa-a");
        assertThat(restaurants.findBySlug(Restaurant.normalizeSlug(" CASA-A "))).isPresent();

        assertThatThrownBy(() -> restaurants.saveAndFlush(Restaurant.create("CASA-a", "Duplicate")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void invalidSlugIsRejectedBeforePersistence() {
        assertThatThrownBy(() -> Restaurant.create("not a slug!", "Bad"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void staffEmailIsUniquePerRestaurantIgnoringCaseButNotAcrossRestaurants() {
        staff(restaurantA, "dup@example.test");

        assertThatThrownBy(() -> staff(restaurantA, "DUP@example.test"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(staff(restaurantB, "dup@example.test").getId()).isNotNull();
    }

    @Test
    void databaseRejectsNonNormalizedEmailAndSlugWrittenAroundTheEntity() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> jdbc.update(
                "insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status) "
                        + "values (?, ?, 'MiXed@Example.test', 'x', 'h', array['ADMIN'], 'ACTIVE')",
                id, restaurantA.getId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "insert into restaurants (id, slug, name) values (?, 'Upper-Case', 'x')", UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseRejectsEmptyOrUnknownRoles() {
        assertThatThrownBy(() -> jdbc.update(
                "insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status) "
                        + "values (?, ?, 'a@x.test', 'x', 'h', array[]::text[], 'ACTIVE')",
                UUID.randomUUID(), restaurantA.getId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status) "
                        + "values (?, ?, 'b@x.test', 'x', 'h', array['OWNER'], 'ACTIVE')",
                UUID.randomUUID(), restaurantA.getId())).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void refreshTokenCannotPointAtAnotherRestaurantsUser() {
        StaffUser userOfB = staff(restaurantB, "owner@b.test");

        assertThatThrownBy(() -> insertRefreshToken(restaurantA.getId(), userOfB.getId(), (byte) 1))
                .isInstanceOf(DataIntegrityViolationException.class);
        insertRefreshToken(restaurantB.getId(), userOfB.getId(), (byte) 2);
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens", Integer.class)).isEqualTo(1);
    }

    @Test
    void deletingARestaurantCascadesToItsStaffAndTokens() {
        StaffUser userOfA = staff(restaurantA, "owner@a.test");
        insertRefreshToken(restaurantA.getId(), userOfA.getId(), (byte) 3);
        insertCredentialToken(restaurantA.getId(), userOfA.getId(), (byte) 4);
        insertChangeEvent(restaurantA.getId(), userOfA.getId(), userOfA.getId());

        jdbc.update("delete from restaurants where id = ?", restaurantA.getId());

        assertThat(jdbc.queryForObject("select count(*) from staff_users", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events", Integer.class)).isZero();
    }

    @Test
    void aCredentialLinkCannotPointAtAnotherRestaurantsUser() {
        StaffUser userOfB = staff(restaurantB, "owner@b.test");

        assertThatThrownBy(() -> insertCredentialToken(restaurantA.getId(), userOfB.getId(), (byte) 5))
                .isInstanceOf(DataIntegrityViolationException.class);

        insertCredentialToken(restaurantB.getId(), userOfB.getId(), (byte) 6);
        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens", Integer.class)).isEqualTo(1);
    }

    @Test
    void aChangeEventCannotNameAnotherRestaurantsSubjectOrActor() {
        StaffUser userOfA = staff(restaurantA, "owner@a.test");
        StaffUser userOfB = staff(restaurantB, "owner@b.test");

        assertThatThrownBy(() -> insertChangeEvent(restaurantA.getId(), userOfA.getId(), userOfB.getId()))
                .as("a subject from another restaurant").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertChangeEvent(restaurantA.getId(), userOfB.getId(), userOfA.getId()))
                .as("an actor from another restaurant").isInstanceOf(DataIntegrityViolationException.class);

        insertChangeEvent(restaurantA.getId(), userOfA.getId(), userOfA.getId());
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events", Integer.class)).isEqualTo(1);
    }

    @Test
    void onlyOneLiveCredentialLinkPerMemberAndPurposeIsRepresentable() {
        StaffUser userOfA = staff(restaurantA, "owner@a.test");
        insertCredentialToken(restaurantA.getId(), userOfA.getId(), (byte) 7);

        assertThatThrownBy(() -> insertCredentialToken(restaurantA.getId(), userOfA.getId(), (byte) 8))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("update staff_credential_tokens set revoked_at = now() where restaurant_id = ?",
                restaurantA.getId());
        insertCredentialToken(restaurantA.getId(), userOfA.getId(), (byte) 9);
        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens where revoked_at is null "
                + "and consumed_at is null", Integer.class)).isEqualTo(1);
    }

    @Test
    void aCredentialLinkThatIsNeitherAShaDigestNorShortLivedIsRejected() {
        StaffUser userOfA = staff(restaurantA, "owner@a.test");

        assertThatThrownBy(() -> jdbc.update("""
                insert into staff_credential_tokens (id, restaurant_id, user_id, purpose, token_hash, expires_at)
                values (?, ?, ?, 'INVITE', ?, now() + interval '1 hour')
                """, UUID.randomUUID(), restaurantA.getId(), userOfA.getId(), new byte[16]))
                .as("a digest that is not 32 bytes").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                insert into staff_credential_tokens (id, restaurant_id, user_id, purpose, token_hash, created_at,
                    expires_at)
                values (?, ?, ?, 'INVITE', ?, now(), now() - interval '1 hour')
                """, UUID.randomUUID(), restaurantA.getId(), userOfA.getId(), digest((byte) 10)))
                .as("a link that expired before it was created")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                insert into staff_credential_tokens (id, restaurant_id, user_id, purpose, token_hash, expires_at)
                values (?, ?, ?, 'MAGIC_LINK', ?, now() + interval '1 hour')
                """, UUID.randomUUID(), restaurantA.getId(), userOfA.getId(), digest((byte) 11)))
                .as("a purpose the code cannot hold").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                insert into staff_credential_tokens (id, restaurant_id, user_id, purpose, token_hash, expires_at,
                    consumed_at, revoked_at)
                values (?, ?, ?, 'INVITE', ?, now() + interval '1 hour', now(), now())
                """, UUID.randomUUID(), restaurantA.getId(), userOfA.getId(), digest((byte) 12)))
                .as("a link cannot be settled twice").isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aMemberIsEitherInvitedActiveWithAPasswordOrDeactivated() {
        assertThatThrownBy(() -> jdbc.update(
                "insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status) "
                        + "values (?, ?, 'noauth@a.test', 'x', null, array['ADMIN'], 'ACTIVE')",
                UUID.randomUUID(), restaurantA.getId()))
                .as("active with no credential is not representable")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status) "
                        + "values (?, ?, 'ghost@a.test', 'x', 'h', array['ADMIN'], 'PENDING')",
                UUID.randomUUID(), restaurantA.getId()))
                .as("a status the code cannot hold").isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status) "
                + "values (?, ?, 'invited@a.test', 'x', null, array['KITCHEN'], 'INVITED')",
                UUID.randomUUID(), restaurantA.getId());
        assertThat(jdbc.queryForObject("select count(*) from staff_users where status = 'INVITED'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void aChangeEventCannotRecordARoleTheProductDoesNotHave() {
        StaffUser userOfA = staff(restaurantA, "owner@a.test");

        assertThatThrownBy(() -> jdbc.update("""
                insert into staff_change_events (id, restaurant_id, actor_user_id, subject_user_id, action,
                    previous_roles, new_roles)
                values (?, ?, ?, ?, 'ROLES_CHANGED', array['ADMIN'], array['OWNER'])
                """, UUID.randomUUID(), restaurantA.getId(), userOfA.getId(), userOfA.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                insert into staff_change_events (id, restaurant_id, subject_user_id, action)
                values (?, ?, ?, 'PROMOTED')
                """, UUID.randomUUID(), restaurantA.getId(), userOfA.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void allTimestampsAreStoredAsTimestampWithTimeZone() {
        Integer nonUtcCapable = jdbc.queryForObject("""
                select count(*) from information_schema.columns
                where table_schema = 'public'
                  and table_name in ('restaurants', 'staff_users', 'staff_refresh_tokens',
                                     'staff_credential_tokens', 'staff_change_events')
                  and column_name like '%\\_at'
                  and data_type <> 'timestamp with time zone'
                """, Integer.class);

        assertThat(nonUtcCapable).isZero();
    }

    @Test
    void persistedTimestampsRoundTripAsTheSameUtcInstant() {
        java.time.Instant now = java.time.Instant.now();

        assertThat(restaurantA.getCreatedAt()).isBetween(now.minusSeconds(60), now.plusSeconds(60));
        java.time.OffsetDateTime stored = jdbc.queryForObject(
                "select created_at from restaurants where id = ?", java.time.OffsetDateTime.class, restaurantA.getId());
        assertThat(stored.toInstant()).isBetween(now.minusSeconds(60), now.plusSeconds(60));
        Restaurant reloaded = restaurants.findBySlug("casa-a").orElseThrow();
        assertThat(reloaded.getCreatedAt()).isEqualTo(stored.toInstant());
    }

    private void insertRefreshToken(UUID restaurantId, UUID userId, byte seed) {
        jdbc.update("""
                insert into staff_refresh_tokens (id, restaurant_id, user_id, family_id, token_hash, expires_at)
                values (?, ?, ?, ?, ?, now() + interval '30 days')
                """, UUID.randomUUID(), restaurantId, userId, UUID.randomUUID(), digest(seed));
    }

    private void insertCredentialToken(UUID restaurantId, UUID userId, byte seed) {
        jdbc.update("""
                insert into staff_credential_tokens (id, restaurant_id, user_id, purpose, token_hash, expires_at)
                values (?, ?, ?, 'INVITE', ?, now() + interval '7 days')
                """, UUID.randomUUID(), restaurantId, userId, digest(seed));
    }

    private void insertChangeEvent(UUID restaurantId, UUID actorId, UUID subjectId) {
        jdbc.update("""
                insert into staff_change_events (id, restaurant_id, actor_user_id, subject_user_id, action)
                values (?, ?, ?, ?, 'DEACTIVATED')
                """, UUID.randomUUID(), restaurantId, actorId, subjectId);
    }

    private static byte[] digest(byte seed) {
        byte[] hash = new byte[32];
        java.util.Arrays.fill(hash, seed);
        return hash;
    }
}
