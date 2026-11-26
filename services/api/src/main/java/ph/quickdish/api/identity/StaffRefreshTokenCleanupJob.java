package ph.quickdish.api.identity;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Deletes a bounded batch of expired or revoked refresh tokens. V1 intentionally has no session cap. */
@Component
public class StaffRefreshTokenCleanupJob {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final int batchSize;

    public StaffRefreshTokenCleanupJob(JdbcTemplate jdbc, Clock clock,
            @Value("${quickdish.security.refresh-cleanup.batch-size:200}") int batchSize) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.batchSize = Math.max(1, Math.min(batchSize, 1000));
    }

    @Scheduled(fixedDelayString = "${quickdish.security.refresh-cleanup.interval:PT1H}")
    @Transactional
    public int runOnce() {
        return jdbc.update("""
                delete from staff_refresh_tokens where id in (
                    select id from staff_refresh_tokens
                    where expires_at <= ? or revoked_at is not null
                    order by coalesce(revoked_at, expires_at), id limit ?
                )
                """, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), batchSize);
    }
}
