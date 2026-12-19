package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The budget behind {@code POST /overrides}, which verifies a manager's password and is reachable by every
 * signed-in member. Without it the route is a password oracle for every manager's account; with the sign-in
 * throttle instead of it, a cashier mistyping a manager's password would lock that manager out of signing in. So
 * this is {@link LoginThrottle}'s shape over its own key, and the two must not share a counter.
 */
class OverrideThrottleTest {

    private static final Instant START = Instant.parse("2030-01-01T00:00:00Z");
    private static final UUID CASA = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID AZUL = UUID.fromString("22222222-2222-4222-8222-222222222222");

    private final MutableClock clock = new MutableClock(START);
    private final OverrideThrottle throttle = new OverrideThrottle(clock, 100);

    @Test
    void blocksOnTheFifthFailureWithinFifteenMinutes() {
        String key = OverrideThrottle.key(CASA, "manager@casa.test");
        fail(key, 4);
        assertThat(throttle.blockedFor(key)).isEmpty();

        throttle.recordFailure(key);

        assertThat(throttle.blockedFor(key)).contains(OverrideThrottle.WINDOW);
        assertThat(OverrideThrottle.MAX_FAILURES).isEqualTo(5);
    }

    @Test
    void unblocksOnceTheOldestOfTheFiveFailuresLeavesTheWindow() {
        String key = OverrideThrottle.key(CASA, "manager@casa.test");
        throttle.recordFailure(key);
        clock.advance(Duration.ofMinutes(10));
        fail(key, 4);
        assertThat(throttle.blockedFor(key)).contains(Duration.ofMinutes(5));

        clock.advance(Duration.ofMinutes(5));

        assertThat(throttle.blockedFor(key)).isEmpty();
    }

    @Test
    void anApprovalThatSucceedsClearsOnlyThatManagersBudget() {
        String casa = OverrideThrottle.key(CASA, "manager@casa.test");
        String other = OverrideThrottle.key(CASA, "owner@casa.test");
        fail(casa, 5);
        fail(other, 5);

        throttle.reset(casa);

        assertThat(throttle.blockedFor(casa)).isEmpty();
        assertThat(throttle.blockedFor(other)).isPresent();
    }

    @Test
    void theKeyIsTheRestaurantAndTheManagerAndNotTheTerminal() {
        String key = OverrideThrottle.key(CASA, " Manager@Casa.test ");

        assertThat(key).isEqualTo(OverrideThrottle.key(CASA, "manager@casa.test"));
        assertThat(key).as("one restaurant's attempts never spend another's budget")
                .isNotEqualTo(OverrideThrottle.key(AZUL, "manager@casa.test"));
        assertThat(key).isNotEqualTo(OverrideThrottle.key(CASA, "owner@casa.test"));
        assertThat(key).as("the key is a digest, so attacker-supplied text costs fixed memory")
                .hasSize(64).doesNotContain("manager@casa.test");
    }

    @Test
    void memoryIsBoundedAndABlockedManagerSurvivesAFloodOfNewKeys() {
        OverrideThrottle small = new OverrideThrottle(clock, 10);
        String victim = OverrideThrottle.key(CASA, "manager@casa.test");
        for (int attempt = 0; attempt < OverrideThrottle.MAX_FAILURES; attempt++) {
            small.recordFailure(victim);
        }
        for (int flood = 0; flood < 1_000; flood++) {
            small.recordFailure(OverrideThrottle.key(CASA, "flood-" + flood + "@casa.test"));
            clock.advance(Duration.ofMillis(1));
        }

        assertThat(small.trackedKeys()).isLessThanOrEqualTo(10);
        assertThat(small.blockedFor(victim)).isPresent();
    }

    @Test
    void expiredEntriesAreEvictedSoTheMapDoesNotGrowForever() {
        fail(OverrideThrottle.key(CASA, "a@casa.test"), 2);
        fail(OverrideThrottle.key(CASA, "b@casa.test"), 2);
        clock.advance(OverrideThrottle.WINDOW.plusMinutes(1));

        throttle.recordFailure(OverrideThrottle.key(CASA, "c@casa.test"));

        assertThat(throttle.trackedKeys()).isEqualTo(1);
    }

    @Test
    void aManagerWithNoFailuresIsNeverBlocked() {
        assertThat(throttle.blockedFor(OverrideThrottle.key(CASA, "manager@casa.test"))).isEmpty();
        assertThat(throttle.trackedKeys()).isZero();
    }

    private void fail(String key, int times) {
        for (int attempt = 0; attempt < times; attempt++) {
            throttle.recordFailure(key);
        }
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
