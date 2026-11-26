package ph.quickdish.api.catalog;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.storage.ObjectStorage;

/** Durable, bounded retry queue for object deletion after a database image is released. */
@Component
class ObjectDeletionQueue {
    private static final Logger LOG = LoggerFactory.getLogger(ObjectDeletionQueue.class);
    private final JdbcTemplate jdbc;
    private final ObjectStorage storage;
    private final Clock clock;
    private final int batchSize;

    ObjectDeletionQueue(JdbcTemplate jdbc, ObjectStorage storage, Clock clock,
            @Value("${quickdish.storage.product-images.cleanup.batch-size:50}") int batchSize) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.clock = clock;
        this.batchSize = Math.max(1, Math.min(batchSize, 200));
    }

    void enqueue(UUID restaurantId, UUID imageId, String objectKey) {
        jdbc.update("""
                insert into object_deletion_jobs(id,restaurant_id,image_id,object_key,next_attempt_at)
                values(?,?,?,?,?) on conflict(object_key) do nothing
                """, UUID.randomUUID(), restaurantId, imageId, objectKey, utc(clock.instant()));
    }

    void processNow(String objectKey) {
        List<Map<String, Object>> jobs = jdbc.queryForList(
                "select id, object_key, attempt_count from object_deletion_jobs where object_key=?", objectKey);
        if (!jobs.isEmpty()) {
            process(jobs.getFirst());
        }
    }

    @Scheduled(fixedDelayString = "${quickdish.storage.product-images.cleanup.interval:PT1M}")
    @Transactional
    int runOnce() {
        List<Map<String, Object>> jobs = jdbc.queryForList("""
                select id, object_key, attempt_count from object_deletion_jobs
                where next_attempt_at <= ? order by next_attempt_at, created_at limit ? for update skip locked
                """, utc(clock.instant()), batchSize);
        for (Map<String, Object> job : jobs) {
            process(job);
        }
        return jobs.size();
    }

    private void process(Map<String, Object> job) {
        UUID id = (UUID) job.get("id");
        try {
            storage.delete((String) job.get("object_key"));
            jdbc.update("delete from object_deletion_jobs where id=?", id);
        } catch (RuntimeException error) {
            int attempts = ((Number) job.get("attempt_count")).intValue() + 1;
            Instant retry = clock.instant().plus(Duration.ofMinutes(Math.min(60, 1L << Math.min(attempts, 6))));
            jdbc.update("update object_deletion_jobs set attempt_count=?, next_attempt_at=?, last_error_code=? where id=?",
                    attempts, utc(retry), error.getClass().getSimpleName(), id);
            LOG.warn("Product image deletion deferred imageJobId={} attempt={} errorType={}", id, attempts,
                    error.getClass().getSimpleName());
        }
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
