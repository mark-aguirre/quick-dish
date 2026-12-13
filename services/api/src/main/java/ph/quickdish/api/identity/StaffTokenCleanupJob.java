package ph.quickdish.api.identity;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deletes bounded batches of staff tokens that can no longer be used: expired or revoked refresh tokens, and
 * expired, consumed or revoked invitation and password-reset links. A settled token is only a row; keeping it
 * would grow the table without answering any question the staff change log does not already answer.
 *
 * <p>Both deletes share one interval and one batch size, and each is bounded, so the job never holds a long
 * transaction. V1 intentionally has no session cap.
 */
@Component
public class StaffTokenCleanupJob {

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final int batchSize;

    public StaffTokenCleanupJob(JdbcTemplate jdbc, Clock clock,
            @Value("${quickdish.security.refresh-cleanup.batch-size:200}") int batchSize) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.batchSize = Math.max(1, Math.min(batchSize, 1000));
    }

    /** @return how many rows were deleted across both tables */
    @Scheduled(fixedDelayString = "${quickdish.security.refresh-cleanup.interval:PT1H}")
    @Transactional
    public int runOnce() {
        return deleteRefreshTokens() + deleteCredentialTokens();
    }

    int deleteRefreshTokens() {
        return jdbc.update("""
                delete from staff_refresh_tokens where id in (
                    select id from staff_refresh_tokens
                    where expires_at <= ? or revoked_at is not null
                    order by coalesce(revoked_at, expires_at), id limit ?
                )
                """, now(), batchSize);
    }

    int deleteCredentialTokens() {
        return jdbc.update("""
                delete from staff_credential_tokens where id in (
                    select id from staff_credential_tokens
                    where expires_at <= ? or consumed_at is not null or revoked_at is not null
                    order by coalesce(revoked_at, consumed_at, expires_at), id limit ?
                )
                """, now(), batchSize);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
