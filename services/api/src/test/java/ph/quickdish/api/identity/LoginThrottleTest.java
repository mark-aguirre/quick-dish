package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class LoginThrottleTest {
    private static final Instant START = Instant.parse("2030-01-01T00:00:00Z");

    private final MutableClock clock = new MutableClock(START);
    private final LoginThrottle throttle = new LoginThrottle(clock, 100);

    private void fail(String key, int times) {
        for (int i = 0; i < times; i++) {
            throttle.recordFailure(key);
        }
    }

    @Test
    void blocksOnTheFifthFailureWithinFifteenMinutes() {
        fail("a", 4);
        assertThat(throttle.blockedFor("a")).isEmpty();

        throttle.recordFailure("a");

        assertThat(throttle.blockedFor("a")).contains(Duration.ofMinutes(15));
    }

    @Test
    void failuresOlderThanTheWindowDoNotCount() {
        fail("a", 4);
        clock.advance(Duration.ofMinutes(15));
        throttle.recordFailure("a");

        assertThat(throttle.blockedFor("a")).isEmpty();
    }

    @Test
    void unblocksOnceTheOldestOfTheFiveFailuresLeavesTheWindow() {
        throttle.recordFailure("a");
        clock.advance(Duration.ofMinutes(10));
        fail("a", 4);
        assertThat(throttle.blockedFor("a")).contains(Duration.ofMinutes(5));

        clock.advance(Duration.ofMinutes(5));

        assertThat(throttle.blockedFor("a")).isEmpty();
    }

    @Test
    void resetClearsOnlyThatKey() {
        fail("a", 5);
        fail("b", 5);

        throttle.reset("a");

        assertThat(throttle.blockedFor("a")).isEmpty();
        assertThat(throttle.blockedFor("b")).isPresent();
    }

    @Test
    void keysCombineIpRestaurantAndEmailCaseInsensitively() {
        String key = LoginThrottle.key("203.0.113.9", "Casa-Verde", " Owner@Casa.test ");

        assertThat(key).isEqualTo(LoginThrottle.key("203.0.113.9", "casa-verde", "owner@casa.test"));
        assertThat(key).isNotEqualTo(LoginThrottle.key("203.0.113.10", "casa-verde", "owner@casa.test"));
        assertThat(key).isNotEqualTo(LoginThrottle.key("203.0.113.9", "casa-azul", "owner@casa.test"));
        assertThat(key).isNotEqualTo(LoginThrottle.key("203.0.113.9", "casa-verde", "other@casa.test"));
    }

    @Test
    void memoryIsBoundedAndBlockedKeysSurviveAFloodOfNewKeys() {
        LoginThrottle small = new LoginThrottle(clock, 10);
        for (int i = 0; i < 5; i++) {
            small.recordFailure("victim");
        }
        for (int i = 0; i < 1_000; i++) {
            small.recordFailure("flood-" + i);
            clock.advance(Duration.ofMillis(1));
        }

        assertThat(small.trackedKeys()).isLessThanOrEqualTo(10);
        assertThat(small.blockedFor("victim")).isPresent();
    }

    @Test
    void expiredEntriesAreEvictedSoTheMapDoesNotGrowForever() {
        fail("a", 2);
        fail("b", 2);
        clock.advance(Duration.ofMinutes(16));

        throttle.recordFailure("c");

        assertThat(throttle.trackedKeys()).isEqualTo(1);
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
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
