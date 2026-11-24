package ph.quickdish.api.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * V1 failed-login throttle: five failures for the same client address, restaurant and email within
 * 15 minutes block further attempts until the oldest of those failures leaves the window. A successful
 * login resets the key.
 *
 * <p>State is in process memory. It is bounded ({@code maxKeys} entries, expired ones purged), is lost on
 * restart and is not shared between replicas, which is acceptable only while V1 runs one API instance. When
 * the table is full, a new key evicts the quietest key that is not blocked; blocked keys are never evicted, and
 * if every tracked key is blocked a new key goes untracked rather than unblocking a victim. It does not stop a
 * distributed guessing attack on one account from many addresses.
 */
@Component
class LoginThrottle {
    static final int MAX_FAILURES = 5;
    static final Duration WINDOW = Duration.ofMinutes(15);
    private static final int DEFAULT_MAX_KEYS = 10_000;
    private static final Duration PURGE_INTERVAL = Duration.ofMinutes(1);

    private final Clock clock;
    private final int maxKeys;
    private final Map<String, Deque<Instant>> failures = new HashMap<>();
    private Instant lastPurge;

    @Autowired
    LoginThrottle(Clock clock) {
        this(clock, DEFAULT_MAX_KEYS);
    }

    LoginThrottle(Clock clock, int maxKeys) {
        this.clock = clock;
        this.maxKeys = maxKeys;
        this.lastPurge = clock.instant();
    }

    /**
     * The throttle key: a digest of the client address, the normalized restaurant slug and the normalized
     * email, so attacker-controlled text of any length costs fixed memory and keys cannot collide by
     * concatenation.
     */
    static String key(String clientIp, String restaurantSlug, String email) {
        String material = clientIp + '\0' + restaurantSlug.strip().toLowerCase(Locale.ROOT)
                + '\0' + email.strip().toLowerCase(Locale.ROOT);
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

    private void purgeExpiredIfDue(Instant now) {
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
