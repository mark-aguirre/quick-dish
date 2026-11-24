package ph.quickdish.api.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FailureLimiterTest {

    private static final Instant START = Instant.parse("2030-01-01T00:00:00Z");
    private static final Duration WINDOW = Duration.ofMinutes(5);

    private final MutableClock clock = new MutableClock(START);
    private final FailureLimiter limiter = new FailureLimiter(clock, 3, WINDOW, 4);

    private void fail(String key, int times) {
        for (int i = 0; i < times; i++) {
            limiter.reserve(key).fail();
        }
    }

    /** Asks whether the key is blocked, handing the probe's own reservation straight back. */
    private Optional<Duration> blockedFor(String key) {
        FailureLimiter.Reservation probe = limiter.reserve(key);
        probe.release();
        return probe.blockedFor();
    }
    @Test
    void blocksOnTheLastAllowedFailureUntilTheOldestLeavesTheWindow() {
        fail("a", 2);
        assertThat(blockedFor("a")).isEmpty();

        limiter.reserve("a").fail();

        assertThat(blockedFor("a")).contains(WINDOW);
        clock.advance(Duration.ofMinutes(2));
        assertThat(blockedFor("a")).contains(Duration.ofMinutes(3));
        clock.advance(Duration.ofMinutes(3));
        assertThat(blockedFor("a")).isEmpty();
    }

    @Test
    void keysAreIndependent() {
        fail("a", 3);

        assertThat(blockedFor("a")).isPresent();
        assertThat(blockedFor("b")).isEmpty();
    }

    @Test
    void failuresOlderThanTheWindowDoNotCount() {
        fail("a", 2);
        clock.advance(WINDOW);
        limiter.reserve("a").fail();

        assertThat(blockedFor("a")).isEmpty();
    }

    @Test
    void trackedKeysAreBoundedAndBlockedKeysAreNeverEvicted() {
        fail("blocked", 3);
        for (int i = 0; i < 50; i++) {
            limiter.reserve("noise-" + i).fail();
            clock.advance(Duration.ofSeconds(1));
        }

        assertThat(limiter.trackedKeys()).isLessThanOrEqualTo(4);
        assertThat(blockedFor("blocked")).isPresent();
    }

    @Test
    void whenEverythingTrackedIsBlockedANewKeyGoesUntrackedInsteadOfUnblockingAVictim() {
        fail("a", 3);
        fail("b", 3);
        fail("c", 3);
        fail("d", 3);

        fail("e", 3);

        assertThat(limiter.trackedKeys()).isEqualTo(4);
        assertThat(blockedFor("e")).isEmpty();
        assertThat(blockedFor("a")).isPresent();
    }

    @Test
    void expiredEntriesArePurgedSoTheTableDoesNotGrowForever() {
        fail("a", 1);
        fail("b", 1);
        clock.advance(WINDOW.plusMinutes(2));

        limiter.reserve("c").fail();

        assertThat(limiter.trackedKeys()).isEqualTo(1);
    }

    @Test
    void attemptsInFlightCountTowardTheThresholdSoSimultaneousOnesCannotAllPass() {
        FailureLimiter.Reservation first = limiter.reserve("a");
        FailureLimiter.Reservation second = limiter.reserve("a");
        FailureLimiter.Reservation third = limiter.reserve("a");
        FailureLimiter.Reservation fourth = limiter.reserve("a");
        assertThat(List.of(first, second, third)).allSatisfy(r -> assertThat(r.blockedFor()).isEmpty());
        assertThat(fourth.blockedFor()).contains(Duration.ofSeconds(1));
        third.release();
        assertThat(blockedFor("a")).isEmpty();
    }

    @Test
    void manyThreadsReservingAtOnceAdmitExactlyTheThreshold() throws Exception {
        int callers = 64;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger admitted = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<java.util.concurrent.Future<?>> done = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                done.add(pool.submit(() -> {
                    start.await();
                    if (limiter.reserve("a").blockedFor().isEmpty()) {
                        admitted.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (java.util.concurrent.Future<?> future : done) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(admitted).hasValue(3);
    }

    @Test
    void aReleasedAttemptRecordsNothingAndLeavesNoKeyBehind() {
        limiter.reserve("a").release();
        assertThat(limiter.trackedKeys()).isZero();
        fail("b", 2);
        limiter.reserve("b").release();
        assertThat(blockedFor("b")).isEmpty();
        assertThat(limiter.trackedKeys()).isEqualTo(1);
    }

    @Test
    void settlingTwiceCountsOnceAndNeverFreesAnotherAttemptsSlot() {
        FailureLimiter.Reservation one = limiter.reserve("a");
        FailureLimiter.Reservation other = limiter.reserve("a");
        one.fail();
        one.release();
        one.fail();
        // one failure and one attempt still in flight: a third attempt is admitted, a fourth is refused
        assertThat(limiter.reserve("a").blockedFor()).isEmpty();
        assertThat(limiter.reserve("a").blockedFor()).isPresent();
        other.release();
    }

    @Test
    void aKeyWithAnAttemptInFlightIsNeverEvictedForANewKey() {
        FailureLimiter.Reservation inFlight = limiter.reserve("busy");
        for (int i = 0; i < 20; i++) {
            fail("noise-" + i, 1);
            clock.advance(Duration.ofSeconds(1));
        }
        assertThat(limiter.trackedKeys()).isLessThanOrEqualTo(4);
        inFlight.fail();
        fail("busy", 2);
        assertThat(blockedFor("busy")).isPresent();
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
