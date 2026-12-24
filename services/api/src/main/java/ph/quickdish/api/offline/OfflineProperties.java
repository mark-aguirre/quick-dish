package ph.quickdish.api.offline;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of offline operation ({@code quickdish.offline.*}).
 *
 * <p>The signing key is the server's alone. A catalog snapshot is signed with it when it is issued and the
 * signature is checked by the server when a terminal syncs, so no verification key ever ships to a browser and a
 * tampered snapshot is caught at sync rather than trusted at the till.
 *
 * @param snapshotSigningKey {@code QUICKDISH_OFFLINE_SNAPSHOT_KEY}, at least 32 characters. Left blank, the server
 *        generates one for this boot and says so: snapshots signed before a restart then verify no longer, which
 *        costs a terminal one reload of the catalog and is why a deployment sets the value
 * @param maxBatchSize how many queued acts one sync may carry, which the contract caps at 100 as well. A terminal
 *        with more sends them in parts, so one long outage cannot make a single enormous request
 */
@ConfigurationProperties("quickdish.offline")
public record OfflineProperties(@DefaultValue("") String snapshotSigningKey,
        @DefaultValue("100") int maxBatchSize) {

    /** The shortest key worth having, which is 256 bits of secret written as text. */
    static final int MIN_KEY_LENGTH = 32;

    public OfflineProperties {
        Objects.requireNonNull(snapshotSigningKey, "snapshotSigningKey");
        if (!snapshotSigningKey.isEmpty() && snapshotSigningKey.length() < MIN_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "quickdish.offline.snapshot-signing-key must be at least " + MIN_KEY_LENGTH + " characters");
        }
        if (maxBatchSize < 1 || maxBatchSize > 100) {
            throw new IllegalArgumentException("quickdish.offline.max-batch-size must be 1-100");
        }
    }

    /**
     * The key bytes the snapshot signature is computed with, or a freshly generated key when none is configured.
     * The caller holds the result for the life of the application, so a blank setting means one key per boot.
     */
    byte[] signingKeyBytes() {
        if (snapshotSigningKey.isEmpty()) {
            byte[] generated = new byte[MIN_KEY_LENGTH];
            new SecureRandom().nextBytes(generated);
            return generated;
        }
        return snapshotSigningKey.getBytes(StandardCharsets.UTF_8);
    }

    /** Whether a key was configured at all, which decides whether the service warns at start-up. */
    boolean signingKeyConfigured() {
        return !snapshotSigningKey.isEmpty();
    }

    /** The key is a secret, so it is never part of a log line, a message or a stack trace. */
    @Override
    public String toString() {
        return "OfflineProperties[snapshotSigningKey=***, maxBatchSize=" + maxBatchSize + "]";
    }
}
