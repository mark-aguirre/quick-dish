package ph.quickdish.api.privacy;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the retention purge ({@code quickdish.privacy.*}). Every value has a safe default and is validated at
 * start-up, so a bad one stops the boot instead of failing the first pass at two in the morning.
 *
 * @param retentionEnabled whether the purge runs at all. Set false in tests that assert on-request purging only
 * @param retentionInterval how often a pass runs. Six hours is often enough for a policy measured in years and
 *        rare enough to be invisible
 * @param batchSize how many claims, change events and contacts one pass destroys per restaurant, which bounds its
 *        work and keeps each write transaction short
 * @param tenantPageSize how many restaurants the outer loop reads at a time
 */
@ConfigurationProperties("quickdish.privacy")
public record PrivacyProperties(
        @DefaultValue("true") boolean retentionEnabled,
        @DefaultValue("PT6H") Duration retentionInterval,
        @DefaultValue("200") int batchSize,
        @DefaultValue("100") int tenantPageSize) {

    public PrivacyProperties {
        Objects.requireNonNull(retentionInterval, "retentionInterval");
        if (retentionInterval.compareTo(Duration.ofMinutes(1)) < 0
                || retentionInterval.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException(
                    "quickdish.privacy.retention-interval must be between 1 minute and 24 hours");
        }
        if (batchSize < 1 || batchSize > 10_000) {
            throw new IllegalArgumentException("quickdish.privacy.batch-size must be 1-10000");
        }
        if (tenantPageSize < 1 || tenantPageSize > 1_000) {
            throw new IllegalArgumentException("quickdish.privacy.tenant-page-size must be 1-1000");
        }
    }
}
