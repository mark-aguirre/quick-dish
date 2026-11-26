package ph.quickdish.api.common.observability;

import org.springframework.boot.health.contributor.Health;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.storage.ObjectStorage;

/** Readiness dependency for the product-image object store. */
@Component
public final class ObjectStorageHealthIndicator implements HealthIndicator {
    private final ObjectStorage storage;
    private final boolean enabled;

    @Autowired
    public ObjectStorageHealthIndicator(ObjectStorage storage,
            @Value("${quickdish.storage.health-check-enabled:true}") boolean enabled) {
        this.storage = storage;
        this.enabled = enabled;
    }

    public ObjectStorageHealthIndicator(ObjectStorage storage) {
        this(storage, true);
    }

    @Override
    public Health health() {
        if (!enabled) {
            return Health.up().withDetail("check", "disabled").build();
        }
        try {
            storage.checkHealth();
            return Health.up().build();
        } catch (RuntimeException error) {
            return Health.down().withDetail("error", error.getClass().getSimpleName()).build();
        }
    }
}
