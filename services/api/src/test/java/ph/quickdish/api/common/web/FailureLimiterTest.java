package ph.quickdish.api.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class FailureLimiterTest {

    private static final Instant START = Instant.parse("2030-01-01T00:00:00Z");
    private static final Duration WINDOW = Duration.ofMinutes(5);

    private final MutableClock clock = new MutableClock(START);
    private final FailureLimiter limiter = new FailureLimiter(clock, 3, WINDOW, 4);

    private void fail(String key, int times) {
        for (int i = 0; i < times; i++) {
            limiter.recordFailure(key);
        }
    }

    @Test
    void blocksOnTheLastAllowedFailureUntilTheOldestLeavesTheWindow() {
        fail("a", 2);
        assertThat(limiter.blockedFor("a")).isEmpty();

        limiter.recordFailure("a");

        assertThat(limiter.blockedFor("a")).contains(WINDOW);
        clock.advance(Duration.ofMinutes(2));
        assertThat(limiter.blockedFor("a")).contains(Duration.ofMinutes(3));
        clock.advance(Duration.ofMinutes(3));
        assertThat(limiter.blockedFor("a")).isEmpty();
    }

    @Test
    void keysAreIndependent() {
        fail("a", 3);

        assertThat(limiter.blockedFor("a")).isPresent();
        assertThat(limiter.blockedFor("b")).isEmpty();
    }

    @Test
    void failuresOlderThanTheWindowDoNotCount() {
        fail("a", 2);
        clock.advance(WINDOW);
        limiter.recordFailure("a");

        assertThat(limiter.blockedFor("a")).isEmpty();
    }

    @Test
    void trackedKeysAreBoundedAndBlockedKeysAreNeverEvicted() {
        fail("blocked", 3);
        for (int i = 0; i < 50; i++) {
            limiter.recordFailure("noise-" + i);
            clock.advance(Duration.ofSeconds(1));
        }

        assertThat(limiter.trackedKeys()).isLessThanOrEqualTo(4);
        assertThat(limiter.blockedFor("blocked")).isPresent();
    }

    @Test
    void whenEverythingTrackedIsBlockedANewKeyGoesUntrackedInsteadOfUnblockingAVictim() {
        fail("a", 3);
        fail("b", 3);
        fail("c", 3);
        fail("d", 3);

        fail("e", 3);

        assertThat(limiter.trackedKeys()).isEqualTo(4);
        assertThat(limiter.blockedFor("e")).isEmpty();
        assertThat(limiter.blockedFor("a")).isPresent();
    }

    @Test
    void expiredEntriesArePurgedSoTheTableDoesNotGrowForever() {
        fail("a", 1);
        fail("b", 1);
        clock.advance(WINDOW.plusMinutes(2));

        limiter.recordFailure("c");

        assertThat(limiter.trackedKeys()).isEqualTo(1);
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
