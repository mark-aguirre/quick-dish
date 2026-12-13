package ph.quickdish.api.catalog;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sweeps a bounded batch of old uploads that were never attached to a product. An image a restaurant uses as its
 * logo is attached too, so the sweep leaves it alone; without that exception a logo would vanish a day after it
 * was set.
 */
@Component
class ProductImageMaintenanceJob {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final int batchSize;
    private final Duration staleAfter;

    ProductImageMaintenanceJob(JdbcTemplate jdbc, Clock clock,
            @Value("${quickdish.storage.product-images.cleanup.batch-size:50}") int batchSize,
            @Value("${quickdish.storage.product-images.cleanup.unattached-after:PT24H}") Duration staleAfter) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.batchSize = Math.max(1, Math.min(batchSize, 200));
        this.staleAfter = staleAfter;
    }

    @Scheduled(fixedDelayString = "${quickdish.storage.product-images.cleanup.sweep-interval:PT1H}")
    @Transactional
    int sweepOnce() {
        return jdbc.update("""
                with stale as (
                    select i.id, i.restaurant_id, i.object_key from product_images i
                    where i.created_at < ? and not exists (
                        select 1 from products p where p.restaurant_id=i.restaurant_id and p.image_id=i.id)
                    and not exists (
                        select 1 from restaurants r where r.id=i.restaurant_id and r.logo_image_id=i.id)
                    order by i.created_at limit ? for update skip locked
                ), queued as (
                    insert into object_deletion_jobs(id,restaurant_id,image_id,object_key,next_attempt_at)
                    select gen_random_uuid(), restaurant_id, id, object_key, ? from stale
                    on conflict(object_key) do nothing returning object_key
                )
                delete from product_images where object_key in (select object_key from queued)
                """, OffsetDateTime.ofInstant(clock.instant().minus(staleAfter), ZoneOffset.UTC), batchSize,
                OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }
}
