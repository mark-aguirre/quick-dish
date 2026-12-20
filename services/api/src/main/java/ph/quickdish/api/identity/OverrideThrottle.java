package ph.quickdish.api.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Failed-credential throttle for manager overrides: five failures for the same restaurant and manager email within
 * 15 minutes block further attempts until the oldest of those failures leaves the window. A successful approval
 * resets the key.
 *
 * <p>It exists because {@code POST /overrides} verifies a manager's password and is reachable by every signed-in
 * member: without a budget of its own it is a password oracle for every manager's account. It is not
 * {@link LoginThrottle}, because that key and that counter are the sign-in budget, and a cashier mistyping a
 * manager's password must not be able to lock the manager out of signing in.
 *
 * <p>The key is the restaurant and the manager, not the client address: the terminal is the restaurant's own, so
 * the address adds nothing, and keying on it would let a second terminal spend a fresh budget on the same account.
 * State is in process memory, bounded and lost on restart, which is acceptable only while V1 runs one API
 * instance, exactly as for the sign-in throttle.
 */
@Component
class OverrideThrottle {
    static final int MAX_FAILURES = 5;
    static final Duration WINDOW = Duration.ofMinutes(15);
    private static final int DEFAULT_MAX_KEYS = 10_000;
    /** How often the map is swept for keys whose failures have all left the window, as for sign-in. */
    private static final Duration PURGE_INTERVAL = Duration.ofMinutes(1);

    private final Clock clock;
    private final int maxKeys;
    private final Map<String, Deque<Instant>> failures = new HashMap<>();
    private Instant lastPurge;

    @Autowired
    OverrideThrottle(Clock clock) {
        this(clock, DEFAULT_MAX_KEYS);
    }

    OverrideThrottle(Clock clock, int maxKeys) {
        this.clock = clock;
        this.maxKeys = maxKeys;
    }

    /** A digest of the restaurant and the normalized manager email, so attacker text costs fixed memory. */
    static String key(UUID restaurantId, String managerEmail) {
        String material = restaurantId + "\0" + managerEmail.strip().toLowerCase(Locale.ROOT);
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    /** How long the caller must wait, or empty when attempts are allowed. */
    synchronized Optional<Duration> blockedFor(String key) {
        Instant now = clock.instant();
        Deque<Instant> recent = failures.get(key);
        if (recent == null) {
            return Optional.empty();
        }
        dropExpired(recent, now);
        if (recent.isEmpty()) {
            failures.remove(key);
            return Optional.empty();
        }
        return recent.size() >= MAX_FAILURES
                ? Optional.of(Duration.between(now, recent.peekFirst().plus(WINDOW)))
                : Optional.empty();
    }

    synchronized void recordFailure(String key) {
        Instant now = clock.instant();
        purgeExpiredIfDue(now);
        Deque<Instant> recent = failures.get(key);
        if (recent == null) {
            if (failures.size() >= maxKeys && !makeRoom(now)) {
                return;
            }
            recent = new ArrayDeque<>(MAX_FAILURES);
            failures.put(key, recent);
        }
        dropExpired(recent, now);
        recent.addLast(now);
        while (recent.size() > MAX_FAILURES) {
            recent.removeFirst();
        }
    }

    synchronized void reset(String key) {
        failures.remove(key);
    }

    synchronized int trackedKeys() {
        return failures.size();
    }

    private void dropExpired(Deque<Instant> recent, Instant now) {
        while (!recent.isEmpty() && !recent.peekFirst().plus(WINDOW).isAfter(now)) {
            recent.removeFirst();
        }
    }

    /** Drops keys whose failures have all left the window, so a quiet restaurant's map empties itself. */
    private void purgeExpiredIfDue(Instant now) {
        if (lastPurge == null) {
            // The first failure starts the interval. The clock is deliberately not read in the constructor: this
            // bean is built while the context starts, and the first thing it would do is depend on a collaborator
            // being ready, which is the one moment it is not.
            lastPurge = now;
            return;
        }
        if (Duration.between(lastPurge, now).compareTo(PURGE_INTERVAL) < 0) {
            return;
        }
        lastPurge = now;
        failures.values().removeIf(recent -> {
            dropExpired(recent, now);
            return recent.isEmpty();
        });
    }

    /** Frees one slot by evicting the quietest key that is not blocked; false when every key is blocked. */
    private boolean makeRoom(Instant now) {
        String victim = null;
        Instant victimLastFailure = null;
        for (Map.Entry<String, Deque<Instant>> entry : failures.entrySet()) {
            Deque<Instant> recent = entry.getValue();
            dropExpired(recent, now);
            if (recent.isEmpty()) {
                failures.remove(entry.getKey());
                return true;
            }
            Instant last = recent.peekLast();
            boolean blocked = recent.size() >= MAX_FAILURES;
            if (!blocked && (victimLastFailure == null || last.isBefore(victimLastFailure))) {
                victim = entry.getKey();
                victimLastFailure = last;
            }
        }
        if (victim == null) {
            return false;
        }
        failures.remove(victim);
        return true;
    }
}
