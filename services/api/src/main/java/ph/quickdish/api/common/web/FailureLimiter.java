package ph.quickdish.api.common.web;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Counts recent failures per opaque key and blocks a key once it has {@code maxFailures} failures inside the
 * sliding {@code window}. The block lifts when the oldest of those failures leaves the window.
 *
 * <p>State is in process memory and bounded by {@code maxKeys}: expired keys are purged, and when the table is
 * still full a new key evicts the quietest key that is not blocked. Blocked keys are never evicted; if every
 * tracked key is blocked, a new key goes untracked rather than unblocking someone. It is lost on restart and not
 * shared between replicas, which is acceptable while V1 runs one API instance.
 */
final class FailureLimiter {

    private static final Duration PURGE_INTERVAL = Duration.ofMinutes(1);

    private final Clock clock;
    private final int maxFailures;
    private final Duration window;
    private final int maxKeys;
    private final Map<String, Deque<Instant>> failures = new HashMap<>();
    private Instant lastPurge;

    FailureLimiter(Clock clock, int maxFailures, Duration window, int maxKeys) {
        this.clock = clock;
        this.maxFailures = maxFailures;
        this.window = window;
        this.maxKeys = maxKeys;
        this.lastPurge = clock.instant();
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
        return recent.size() >= maxFailures
                ? Optional.of(Duration.between(now, recent.peekFirst().plus(window)))
                : Optional.empty();
    }

    synchronized void recordFailure(String key) {
        Instant now = clock.instant();
        purgeIfDue(now);
        Deque<Instant> recent = failures.get(key);
        if (recent == null) {
            if (failures.size() >= maxKeys) {
                purgeExpired(now);
                if (failures.size() >= maxKeys && !evictQuietestUnblocked(now)) {
                    return;
                }
            }
            recent = new ArrayDeque<>();
            failures.put(key, recent);
        }
        dropExpired(recent, now);
        if (recent.size() >= maxFailures) {
            recent.pollFirst();
        }
        recent.addLast(now);
    }

    synchronized int trackedKeys() {
        return failures.size();
    }

    private void dropExpired(Deque<Instant> recent, Instant now) {
        while (!recent.isEmpty() && !recent.peekFirst().plus(window).isAfter(now)) {
            recent.pollFirst();
        }
    }

    private void purgeIfDue(Instant now) {
        if (!lastPurge.plus(PURGE_INTERVAL).isAfter(now)) {
            purgeExpired(now);
        }
    }

    private void purgeExpired(Instant now) {
        lastPurge = now;
        failures.values().removeIf(recent -> {
            dropExpired(recent, now);
            return recent.isEmpty();
        });
    }

    /** Removes the key whose latest failure is oldest among keys that are not blocked. */
    private boolean evictQuietestUnblocked(Instant now) {
        String victim = null;
        Instant victimLastFailure = null;
        for (Map.Entry<String, Deque<Instant>> entry : failures.entrySet()) {
            Deque<Instant> recent = entry.getValue();
            if (recent.size() >= maxFailures && recent.peekFirst().plus(window).isAfter(now)) {
                continue;
            }
            Instant last = recent.peekLast();
            if (victim == null || last.isBefore(victimLastFailure)) {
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
