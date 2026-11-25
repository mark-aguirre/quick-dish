package ph.quickdish.api.kitchen;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the live kitchen stream ({@code quickdish.kitchen.events.*}). Every value has a safe default and is
 * validated at start-up, so a bad value stops the boot instead of failing the first connection.
 *
 * @param heartbeatInterval how often an idle connection gets a comment line, so a proxy does not close it as idle;
 *        keep it well below the shortest idle timeout on the path (proxies commonly use 60 seconds)
 * @param maxConnectionAge how long one connection lives before the server ends it and the client reconnects. The
 *        staff member is authenticated only when connecting, so this bounds how long a revoked or expired session can
 *        keep receiving events; the default equals the access-token lifetime
 * @param maxClientsPerTenant the most simultaneous connections one restaurant may hold; further ones get {@code 429}
 * @param clientBuffer how many events may wait for one slow client before it is dropped (it reconnects and refetches
 *        the board, so nothing is lost)
 */
@ConfigurationProperties("quickdish.kitchen.events")
public record KitchenEventProperties(
        @DefaultValue("15s") Duration heartbeatInterval,
        @DefaultValue("15m") Duration maxConnectionAge,
        @DefaultValue("50") int maxClientsPerTenant,
        @DefaultValue("64") int clientBuffer) {

    public KitchenEventProperties {
        Objects.requireNonNull(heartbeatInterval, "heartbeatInterval");
        Objects.requireNonNull(maxConnectionAge, "maxConnectionAge");
        if (heartbeatInterval.isNegative() || heartbeatInterval.isZero()
                || heartbeatInterval.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalArgumentException(
                    "quickdish.kitchen.events.heartbeat-interval must be positive and at most 5 minutes");
        }
        if (maxConnectionAge.compareTo(Duration.ofSeconds(1)) < 0 || maxConnectionAge.compareTo(Duration.ofHours(24)) > 0) {
            throw new IllegalArgumentException(
                    "quickdish.kitchen.events.max-connection-age must be between 1 second and 24 hours");
        }
        if (maxClientsPerTenant < 1 || maxClientsPerTenant > 10_000) {
            throw new IllegalArgumentException("quickdish.kitchen.events.max-clients-per-tenant must be 1-10000");
        }
        if (clientBuffer < 1 || clientBuffer > 10_000) {
            throw new IllegalArgumentException("quickdish.kitchen.events.client-buffer must be 1-10000");
        }
    }
}
