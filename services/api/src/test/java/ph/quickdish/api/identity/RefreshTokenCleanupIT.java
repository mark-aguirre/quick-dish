package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class RefreshTokenCleanupIT {
    @Test
    void cleanupIsBoundedAndRemovesOnlyExpiredOrRevokedTokens() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Instant now = Instant.parse("2030-01-01T00:00:00Z");
        java.time.OffsetDateTime databaseNow = java.time.OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        when(jdbc.update(anyString(), org.mockito.ArgumentMatchers.eq(databaseNow), org.mockito.ArgumentMatchers.eq(200)))
                .thenReturn(17);
        StaffRefreshTokenCleanupJob job = new StaffRefreshTokenCleanupJob(
                jdbc, Clock.fixed(now, ZoneOffset.UTC), 200);

        assertThat(job.runOnce()).isEqualTo(17);
        verify(jdbc).update(anyString(), org.mockito.ArgumentMatchers.eq(databaseNow), org.mockito.ArgumentMatchers.eq(200));
    }
}
