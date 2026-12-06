package ph.quickdish.api.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class TokenBucketLimiterTest {

    private static final Instant START = Instant.parse("2030-01-01T00:00:00Z");
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final int LIMIT = 3;

    private final MutableClock clock = new MutableClock(START);
    private final TokenBucketLimiter limiter = new TokenBucketLimiter(clock, LIMIT, WINDOW, 4);

    /** Spends the key's whole budget, asserting every request of it is admitted. */
    private void spendBudget(String key) {
        for (int i = 0; i < LIMIT; i++) {
            assertThat(limiter.tryConsume(key).admitted()).as("request %d of the budget", i).isTrue();
        }
    }

    @Test
    void admitsExactlyTheBurstAndRefusesTheNextRequest() {
        for (int i = 0; i < LIMIT; i++) {
            TokenBucketLimiter.Decision decision = limiter.tryConsume("a");
            assertThat(decision.admitted()).as("request %d", i).isTrue();
            assertThat(decision.remaining()).isEqualTo(LIMIT - 1 - i);
            assertThat(decision.retryAfter()).isNull();
            assertThat(decision.untracked()).isFalse();
        }

        TokenBucketLimiter.Decision refused = limiter.tryConsume("a");

        assertThat(refused.admitted()).isFalse();
        assertThat(refused.remaining()).isZero();
        assertThat(refused.untracked()).isFalse();
    }

    @Test
    void aRefusalReportsHowLongUntilOneTokenAccrues() {
        spendBudget("a");

        Duration wait = limiter.tryConsume("a").retryAfter();

        // One of three tokens per minute accrues in twenty seconds, and never less than a whole second.
        assertThat(wait).isGreaterThanOrEqualTo(Duration.ofSeconds(1)).isEqualTo(WINDOW.dividedBy(LIMIT));
        clock.advance(Duration.ofSeconds(19));
        assertThat(limiter.tryConsume("a").admitted()).as("still short of one token").isFalse();
        clock.advance(Duration.ofSeconds(2));
        assertThat(limiter.tryConsume("a").admitted()).isTrue();
    }

    @Test
    void tokensAccrueInProportionToTheTimePassedAndNeverExceedTheLimit() {
        spendBudget("a");
        clock.advance(Duration.ofSeconds(40)); // two of three tokens per minute

        assertThat(limiter.tryConsume("a").remaining()).isEqualTo(1);
        assertThat(limiter.tryConsume("a").admitted()).isTrue();
        assertThat(limiter.tryConsume("a").admitted()).isFalse();

        clock.advance(WINDOW.multipliedBy(10)); // idle far longer than one window

        assertThat(limiter.tryConsume("a").remaining()).as("capped at the burst, not accumulated")
                .isEqualTo(LIMIT - 1);
    }

    @Test
    void aClockThatMovesBackwardsAccruesNothing() {
        spendBudget("a");

        clock.advance(Duration.ofSeconds(-30));

        assertThat(limiter.tryConsume("a").admitted()).isFalse();
    }

    @Test
    void twoKeysNeverShareABudget() {
        spendBudget("a");
        assertThat(limiter.tryConsume("a").admitted()).isFalse();

        spendBudget("b");

        assertThat(limiter.tryConsume("b").admitted()).isFalse();
        assertThat(limiter.trackedKeys()).isEqualTo(2);
    }

    @Test
    void theTableStaysWithinMaxKeysHoweverManyDistinctKeysArrive() {
        TokenBucketLimiter bounded = new TokenBucketLimiter(clock, LIMIT, WINDOW, 100);
        int untracked = 0;

        for (int i = 0; i < 50_000; i++) {
            if (bounded.tryConsume("key-" + i).untracked()) {
                untracked++;
            }
        }

        assertThat(bounded.trackedKeys()).isLessThanOrEqualTo(100);
        assertThat(untracked).as("a full table admits rather than refuses, and says so").isPositive();
    }

    @Test
    void aBucketBackAtFullCapacityIsEvictedAndAPartlySpentOneIsKept() {
        TokenBucketLimiter full = new TokenBucketLimiter(clock, LIMIT, WINDOW, 2);
        full.tryConsume("idle"); // two tokens left, and nothing spent after this
        for (int i = 0; i < LIMIT; i++) {
            full.tryConsume("busy");
        }
        assertThat(full.trackedKeys()).isEqualTo(2);
        // Just short of the purge interval, so only the full table triggers the eviction below.
        clock.advance(Duration.ofSeconds(59));

        assertThat(full.tryConsume("new").admitted()).as("a new key is tracked, not refused").isTrue();

        assertThat(full.trackedKeys()).as("the replenished key made room; the throttled one stayed").isEqualTo(2);
        // 'busy' accrued 2.95 of its 3 tokens, so it admits two more and no third: its state survived.
        assertThat(full.tryConsume("busy").admitted()).isTrue();
        assertThat(full.tryConsume("busy").admitted()).isTrue();
        assertThat(full.tryConsume("busy").admitted()).as("never silently unblocked").isFalse();
    }

    @Test
    void expiredKeysArePurgedSoTheTableDoesNotGrowForever() {
        limiter.tryConsume("a");
        limiter.tryConsume("b");
        clock.advance(WINDOW.plusSeconds(1));

        limiter.tryConsume("c");

        assertThat(limiter.trackedKeys()).isEqualTo(1);
    }

    @Test
    void clearForgetsEveryKey() {
        spendBudget("a");
        spendBudget("b");
        assertThat(limiter.trackedKeys()).isEqualTo(2);

        limiter.clear();

        assertThat(limiter.trackedKeys()).isZero();
        assertThat(limiter.tryConsume("a").admitted()).isTrue();
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
