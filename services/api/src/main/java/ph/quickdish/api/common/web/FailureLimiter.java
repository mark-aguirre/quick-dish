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
 * Counts recent failures per opaque key and blocks a key once failures plus in-flight attempts reach
 * {@code maxFailures} inside the sliding {@code window}. The block lifts when the oldest failure leaves the window.
 *
 * <p>Admission is a {@linkplain #reserve reservation}: the attempt is counted before the work starts, then settled
 * as a {@linkplain Reservation#fail failure} or {@linkplain Reservation#release released} when it turns out fine.
 * Because the check and the count happen under one lock, any number of simultaneous attempts together cannot pass
 * the threshold; they are not counted only after they finish. A reservation that is never settled would pin its key
 * forever, so callers must settle in a {@code finally} block (settling twice is harmless).
 *
 * <p>State is in process memory and bounded by {@code maxKeys}: keys with no failures and nothing in flight are
 * removed at once, expired keys are purged, and when the table is still full a new key evicts the quietest key that
 * is neither blocked nor in flight. Blocked keys are never evicted; if every tracked key is blocked or in flight, a
 * new key goes untracked (admitted, not counted) rather than unblocking someone. State is lost on restart and not
 * shared between replicas, which is acceptable while V1 runs one API instance.
 */
final class FailureLimiter {
    private static final Duration PURGE_INTERVAL = Duration.ofMinutes(1);
    private static final Duration IN_FLIGHT_RETRY = Duration.ofSeconds(1);

    private final Clock clock;
    private final int maxFailures;
    private final Duration window;
    private final int maxKeys;
    private final Map<String, Entry> entries = new HashMap<>();
    private Instant lastPurge;

    FailureLimiter(Clock clock, int maxFailures, Duration window, int maxKeys) {
        this.clock = clock;
        this.maxFailures = maxFailures;
        this.window = window;
        this.maxKeys = maxKeys;
        this.lastPurge = clock.instant();
    }

    /** What is known about one key. Touched only while holding the limiter lock. */
    private static final class Entry {
        private final String key;
        private final Deque<Instant> failures = new ArrayDeque<>();
        private int inFlight;

        private Entry(String key) {
            this.key = key;
        }
    }

    /** One admitted or refused attempt on a key. */
    final class Reservation {
        private final Entry entry;
        private final Duration retryAfter;
        private boolean open;

        private Reservation(Entry entry, Duration retryAfter) {
            this.entry = entry;
            this.retryAfter = retryAfter;
            this.open = entry != null;
        }

        /** How long the caller must wait, or empty when the attempt was admitted. */
        Optional<Duration> blockedFor() {
            return Optional.ofNullable(retryAfter);
        }

        /** Turns the reservation into a recorded failure. No effect once settled, or when refused or untracked. */
        void fail() {
            settle(true);
        }

        /** Gives the reservation back without recording a failure. No effect once settled. */
        void release() {
            settle(false);
        }

        private void settle(boolean failed) {
            synchronized (FailureLimiter.this) {
                if (!open) {
                    return;
                }
                open = false;
                entry.inFlight--;
                Instant now = clock.instant();
                dropExpired(entry.failures, now);
                if (failed) {
                    if (entry.failures.size() >= maxFailures) {
                        entry.failures.pollFirst();
                    }
                    entry.failures.addLast(now);
                } else if (entry.failures.isEmpty() && entry.inFlight == 0 && entries.get(entry.key) == entry) {
                    entries.remove(entry.key);
                }
            }
        }
    }

    /** Admits or refuses one attempt on the key and, when admitted and tracked, counts it as in flight. */
    synchronized Reservation reserve(String key) {
        Instant now = clock.instant();
        purgeIfDue(now);
        Entry entry = entries.get(key);
        if (entry != null) {
            dropExpired(entry.failures, now);
            if (entry.failures.size() + entry.inFlight >= maxFailures) {
                Duration retry = entry.failures.size() >= maxFailures
                        ? Duration.between(now, entry.failures.peekFirst().plus(window))
                        : IN_FLIGHT_RETRY;
                return new Reservation(null, retry);
            }
        } else {
            if (entries.size() >= maxKeys) {
                purgeExpired(now);
                if (entries.size() >= maxKeys && !evictQuietestSettled(now)) {
                    return new Reservation(null, null);
                }
            }
            entry = new Entry(key);
            entries.put(key, entry);
        }
        entry.inFlight++;
        return new Reservation(entry, null);
    }

    synchronized int trackedKeys() {
        return entries.size();
    }

    /** Forgets every key. For tests and operator recovery; attempts already in flight settle harmlessly. */
    synchronized void clear() {
        entries.clear();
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
        entries.values().removeIf(entry -> {
            dropExpired(entry.failures, now);
            return entry.failures.isEmpty() && entry.inFlight == 0;
        });
    }

    /** Removes the key whose latest failure is oldest among keys that are neither blocked nor in flight. */
    private boolean evictQuietestSettled(Instant now) {
        Entry victim = null;
        for (Entry entry : entries.values()) {
            boolean blocked = entry.failures.size() >= maxFailures
                    && entry.failures.peekFirst().plus(window).isAfter(now);
            if (blocked || entry.inFlight > 0 || entry.failures.isEmpty()) {
                continue;
            }
            if (victim == null || entry.failures.peekLast().isBefore(victim.failures.peekLast())) {
                victim = entry;
            }
        }
        if (victim == null) {
            return false;
        }
        entries.remove(victim.key);
        return true;
    }
}
