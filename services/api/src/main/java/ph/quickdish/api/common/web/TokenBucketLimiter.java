package ph.quickdish.api.common.web;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * One category's request budget: every key gets {@code limit} tokens per {@code window}, spends one per request and
 * is refused while it has none. Tokens accrue continuously rather than resetting on a boundary, so a client that
 * keeps to the rate is never refused, and an idle key is back at {@code limit} (the burst size) after one window.
 *
 * <p>Checking and spending happen under one lock, so any number of simultaneous requests on one key together cannot
 * pass the threshold.
 *
 * <p>State is in process memory and bounded by {@code maxKeys}. Expired keys are purged at most once per
 * {@code PURGE_INTERVAL}, and when the table is full every bucket that is back at full capacity is dropped first:
 * such a bucket carries no state and is indistinguishable from a key never seen, so dropping it can never unblock a
 * throttled key. When nothing is droppable the request is admitted <em>untracked</em> (not counted, reported in the
 * {@link Decision}), because a full table must not become the outage; the caller counts those so an operator can
 * raise {@code maxKeys}. State is lost on restart and not shared between replicas, which is correct only while V1
 * runs one API instance.
 */
final class TokenBucketLimiter {
    private static final Duration PURGE_INTERVAL = Duration.ofMinutes(1);

    private final Clock clock;
    private final int limit;
    private final Duration window;
    private final int maxKeys;
    private final Map<String, Bucket> buckets = new HashMap<>();
    private Instant lastPurge;

    TokenBucketLimiter(Clock clock, int limit, Duration window, int maxKeys) {
        this.clock = clock;
        this.limit = limit;
        this.window = window;
        this.maxKeys = maxKeys;
        this.lastPurge = clock.instant();
    }

    /**
     * The outcome of one request on one key.
     *
     * @param admitted whether the request may proceed
     * @param remaining tokens the key has left, zero when refused
     * @param retryAfter how long until one token accrues, null when admitted
     * @param untracked whether the key could not be tracked because the table was full; the request was admitted
     *        without being counted
     */
    record Decision(boolean admitted, int remaining, Duration retryAfter, boolean untracked) {
    }

    /** Spends one token for the key, or refuses the request when the key has none. */
    synchronized Decision tryConsume(String key) {
        Instant now = clock.instant();
        purgeIfDue(now);
        Bucket bucket = buckets.get(key);
        if (bucket == null) {
            if (buckets.size() >= maxKeys) {
                purgeReplenished(now);
                if (buckets.size() >= maxKeys) {
                    return new Decision(true, limit - 1, null, true);
                }
            }
            bucket = new Bucket(limit, now);
            buckets.put(key, bucket);
        } else {
            refill(bucket, now);
        }
        if (bucket.tokens < 1.0) {
            return new Decision(false, 0, untilNextToken(bucket), false);
        }
        bucket.tokens -= 1.0;
        return new Decision(true, (int) Math.floor(bucket.tokens), null, false);
    }

    synchronized int trackedKeys() {
        return buckets.size();
    }

    /** Forgets every key. For tests and operator recovery. */
    synchronized void clear() {
        buckets.clear();
    }

    /** What one key is owed. Touched only while holding the limiter lock. */
    private static final class Bucket {
        private double tokens;
        private Instant updatedAt;

        private Bucket(int tokens, Instant updatedAt) {
            this.tokens = tokens;
            this.updatedAt = updatedAt;
        }
    }

    private void refill(Bucket bucket, Instant now) {
        Duration elapsed = Duration.between(bucket.updatedAt, now);
        if (elapsed.isNegative() || elapsed.isZero()) {
            return; // a clock that did not move, or moved back, owes nothing
        }
        bucket.updatedAt = now;
        bucket.tokens = elapsed.compareTo(window) >= 0
                ? limit
                : Math.min(limit, bucket.tokens + (double) elapsed.toNanos() * limit / window.toNanos());
    }

    private Duration untilNextToken(Bucket bucket) {
        double missing = 1.0 - bucket.tokens;
        long nanos = (long) Math.ceil(missing * window.toNanos() / limit);
        return Duration.ofNanos(Math.max(1, nanos));
    }

    private void purgeIfDue(Instant now) {
        if (!lastPurge.plus(PURGE_INTERVAL).isAfter(now)) {
            purgeReplenished(now);
        }
    }

    /** Drops every bucket that is back at full capacity; what remains is only keys that still owe tokens. */
    private void purgeReplenished(Instant now) {
        lastPurge = now;
        Iterator<Bucket> remaining = buckets.values().iterator();
        while (remaining.hasNext()) {
            Bucket bucket = remaining.next();
            refill(bucket, now);
            if (bucket.tokens >= limit) {
                remaining.remove();
            }
        }
    }
}
