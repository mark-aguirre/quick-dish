package ph.quickdish.api.tab;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How long a bill may sit untouched before the sweep flags it, and how many it flags in one pass.
 *
 * @param abandonAfter no round, no payment and no staff act for this long marks the tab as possibly abandoned. The
 *        default is four hours, which is longer than any dinner this product has seen and short enough that a
 *        walkout is noticed the same evening
 * @param batchSize the most tabs one pass flags, so a restaurant with a bad night does not produce one long
 *        transaction
 */
@ConfigurationProperties(prefix = "quickdish.tabs")
public record TabProperties(Duration abandonAfter, Duration interval, Duration initialDelay, int batchSize) {

    public TabProperties {
        abandonAfter = abandonAfter == null ? Duration.ofHours(4) : abandonAfter;
        interval = interval == null ? Duration.ofMinutes(15) : interval;
        initialDelay = initialDelay == null ? Duration.ofMinutes(2) : initialDelay;
        batchSize = batchSize <= 0 ? 50 : batchSize;
        if (abandonAfter.isNegative() || abandonAfter.isZero()) {
            throw new IllegalArgumentException("quickdish.tabs.abandon-after must be positive");
        }
    }
}
