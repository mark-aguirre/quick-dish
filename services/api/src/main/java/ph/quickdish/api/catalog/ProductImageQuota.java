package ph.quickdish.api.catalog;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Serializes and checks each tenant's image count and byte allowance inside the upload transaction. */
@Component
final class ProductImageQuota {
    private final JdbcTemplate jdbc;
    private final int maxCount;
    private final long maxBytes;

    @Autowired
    ProductImageQuota(JdbcTemplate jdbc,
            @Value("${quickdish.storage.product-images.max-count-per-tenant:500}") int maxCount,
            @Value("${quickdish.storage.product-images.max-bytes-per-tenant:524288000}") long maxBytes) {
        this.jdbc = jdbc;
        this.maxCount = maxCount;
        this.maxBytes = maxBytes;
    }

    ProductImageQuota(int maxCount, long maxBytes) {
        this(null, maxCount, maxBytes);
    }

    void requireCapacity(UUID restaurantId, long incomingBytes) {
        jdbc.queryForList("select pg_advisory_xact_lock(hashtext(?))", restaurantId.toString());
        Integer count = jdbc.queryForObject("select count(*) from product_images where restaurant_id=?", Integer.class,
                restaurantId);
        Long bytes = jdbc.queryForObject("select coalesce(sum(size_bytes),0) from product_images where restaurant_id=?",
                Long.class, restaurantId);
        requireCapacity(count == null ? 0 : count, bytes == null ? 0 : bytes, incomingBytes);
    }

    void requireCapacity(int currentCount, long currentBytes, long incomingBytes) {
        if (currentCount >= maxCount || incomingBytes > maxBytes - currentBytes) {
            throw new ImageQuotaExceededException();
        }
    }
}
