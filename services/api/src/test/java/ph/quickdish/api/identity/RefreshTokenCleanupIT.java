package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "quickdish.credential.master-key=1:MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "quickdish.security.jwt.secret=YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXpBQkNERUY=",
        "quickdish.customer-base-url=http://localhost:3000",
        "quickdish.payment.environment=TEST",
        "quickdish.payment.webhook.scheduling=false",
        "quickdish.storage.access-key=test-access",
        "quickdish.storage.secret-key=test-secret",
        "spring.task.scheduling.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
class RefreshTokenCleanupIT {
    private static final Instant NOW = Instant.parse("2030-01-01T00:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void resetDatabase() {
        jdbc.execute("truncate table restaurants cascade");
    }

    @Test
    void deletesMixedExpiredAndRevokedRowsAcrossTenantsInBoundedBatches() {
        UUID tenantA = restaurant("refresh-a");
        UUID tenantB = restaurant("refresh-b");
        UUID userA = user(tenantA, "a@quickdish.test");
        UUID userB = user(tenantB, "b@quickdish.test");
        UUID activeA = token(tenantA, userA, 1, NOW.plusSeconds(3600), null);
        UUID activeB = token(tenantB, userB, 2, NOW.plusSeconds(7200), null);
        token(tenantA, userA, 3, NOW.minusSeconds(1), null);
        token(tenantA, userA, 4, NOW.plusSeconds(3600), NOW.minusSeconds(30));
        token(tenantB, userB, 5, NOW.plusSeconds(3600), NOW.minusSeconds(20));
        StaffTokenCleanupJob job = new StaffTokenCleanupJob(
                jdbc, Clock.fixed(NOW, ZoneOffset.UTC), 2);

        assertThat(job.runOnce()).isEqualTo(2);
        assertThat(job.runOnce()).isEqualTo(1);
        assertThat(job.runOnce()).isZero();
        assertThat(jdbc.queryForList("select id from staff_refresh_tokens order by id", UUID.class))
                .containsExactlyInAnyOrder(activeA, activeB);
        assertThat(jdbc.queryForObject(
                "select count(*) from staff_refresh_tokens where restaurant_id=?", Integer.class, tenantA))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from staff_refresh_tokens where restaurant_id=?", Integer.class, tenantB))
                .isEqualTo(1);
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants(id,slug,name) values(?,?,?)", id, slug, slug);
        return id;
    }

    private UUID user(UUID tenant, String email) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into staff_users(id,restaurant_id,email,display_name,password_hash,roles,status)
                values(?,?,?,'Cleanup Test','hash',array['ADMIN'],'ACTIVE')
                """, id, tenant, email);
        return id;
    }

    private UUID token(UUID tenant, UUID user, int marker, Instant expiresAt, Instant revokedAt) {
        UUID id = UUID.randomUUID();
        byte[] hash = new byte[32];
        Arrays.fill(hash, (byte) marker);
        OffsetDateTime created = OffsetDateTime.ofInstant(NOW.minusSeconds(86400), ZoneOffset.UTC);
        jdbc.update("""
                insert into staff_refresh_tokens(
                    id,restaurant_id,user_id,family_id,token_hash,created_at,expires_at,revoked_at)
                values(?,?,?,?,?,?,?,?)
                """, id, tenant, user, UUID.randomUUID(), hash, created,
                OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC),
                revokedAt == null ? null : OffsetDateTime.ofInstant(revokedAt, ZoneOffset.UTC));
        return id;
    }
}
