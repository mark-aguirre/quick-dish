package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.web.TooManyRequestsException;

/**
 * The request-shaped cap on self-service reset requests. The cap an attacker cannot dodge by changing their
 * address is the per-account one in {@code StaffCredentialService}; this one stops a single caller filling a
 * colleague's mailbox one request at a time.
 */
class PasswordResetThrottleTest {

    private static final String IP = "203.0.113.7";
    private static final String SLUG = "casa-verde";
    private static final String EMAIL = "ana@casa-verde.test";

    /** A clock the test moves by hand, so nothing here waits on real time. */
    private static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2027-03-14T09:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        void advance(Duration amount) {
            now = now.plus(amount);
        }
    }

    @Test
    void fiveRequestsPassAndTheSixthIsRefusedWithARetryAfter() {
        MovableClock clock = new MovableClock();
        PasswordResetThrottle throttle = new PasswordResetThrottle(clock);

        for (int attempt = 0; attempt < PasswordResetThrottle.MAX_ATTEMPTS; attempt++) {
            int number = attempt;
            assertThatCode(() -> throttle.checkAndRecord(IP, SLUG, EMAIL)).as("attempt %d", number)
                    .doesNotThrowAnyException();
        }

        assertThatThrownBy(() -> throttle.checkAndRecord(IP, SLUG, EMAIL))
                .isInstanceOf(TooManyRequestsException.class)
                .hasMessageContaining("Too many password reset requests")
                .extracting(PasswordResetThrottleTest::retryAfterSeconds)
                .satisfies(retryAfter -> assertThat((Long) retryAfter)
                        .isBetween(1L, PasswordResetThrottle.WINDOW.toSeconds() + 1));
    }

    @Test
    void theWindowSlidesSoAnHourLaterTheCallerIsServedAgain() {
        MovableClock clock = new MovableClock();
        PasswordResetThrottle throttle = new PasswordResetThrottle(clock);
        for (int attempt = 0; attempt < PasswordResetThrottle.MAX_ATTEMPTS; attempt++) {
            throttle.checkAndRecord(IP, SLUG, EMAIL);
        }
        assertThatThrownBy(() -> throttle.checkAndRecord(IP, SLUG, EMAIL))
                .isInstanceOf(TooManyRequestsException.class);

        clock.advance(PasswordResetThrottle.WINDOW.plusSeconds(1));

        assertThatCode(() -> throttle.checkAndRecord(IP, SLUG, EMAIL)).doesNotThrowAnyException();
    }

    @Test
    void theWindowExpiresOneAttemptAtATimeRatherThanAllAtOnce() {
        MovableClock clock = new MovableClock();
        PasswordResetThrottle throttle = new PasswordResetThrottle(clock, 3, Duration.ofHours(1), 100);
        throttle.checkAndRecord(IP, SLUG, EMAIL);
        clock.advance(Duration.ofMinutes(30));
        throttle.checkAndRecord(IP, SLUG, EMAIL);
        throttle.checkAndRecord(IP, SLUG, EMAIL);
        assertThatThrownBy(() -> throttle.checkAndRecord(IP, SLUG, EMAIL))
                .isInstanceOf(TooManyRequestsException.class);

        // The first attempt leaves the window; the two from half an hour ago are still counted.
        clock.advance(Duration.ofMinutes(31));

        assertThatCode(() -> throttle.checkAndRecord(IP, SLUG, EMAIL)).doesNotThrowAnyException();
        assertThatThrownBy(() -> throttle.checkAndRecord(IP, SLUG, EMAIL))
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void theKeyIsTheAddressTheRestaurantAndTheEmailTogether() {
        PasswordResetThrottle throttle = new PasswordResetThrottle(new MovableClock());
        for (int attempt = 0; attempt < PasswordResetThrottle.MAX_ATTEMPTS; attempt++) {
            throttle.checkAndRecord(IP, SLUG, EMAIL);
        }

        assertThatThrownBy(() -> throttle.checkAndRecord(IP, SLUG, EMAIL))
                .isInstanceOf(TooManyRequestsException.class);
        assertThatCode(() -> throttle.checkAndRecord("198.51.100.4", SLUG, EMAIL)).doesNotThrowAnyException();
        assertThatCode(() -> throttle.checkAndRecord(IP, "casa-azul", EMAIL)).doesNotThrowAnyException();
        assertThatCode(() -> throttle.checkAndRecord(IP, SLUG, "ben@casa-verde.test")).doesNotThrowAnyException();
        assertThatCode(() -> throttle.checkAndRecord(null, SLUG, EMAIL))
                .as("a caller with no resolved address is still counted").doesNotThrowAnyException();
    }

    @Test
    void anOverLongEmailCostsFixedMemoryBecauseTheKeyIsADigest() {
        PasswordResetThrottle throttle = new PasswordResetThrottle(new MovableClock(), 2, Duration.ofHours(1), 4);
        String huge = "a".repeat(100_000) + "@casa-verde.test";

        throttle.checkAndRecord(IP, SLUG, huge);
        throttle.checkAndRecord(IP, SLUG, huge);

        assertThatThrownBy(() -> throttle.checkAndRecord(IP, SLUG, huge))
                .as("the same address keeps counting against the same key")
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void whenEveryTrackedKeyIsAtItsCapAFurtherCallerIsRefusedRatherThanGrowingTheMap() {
        PasswordResetThrottle throttle = new PasswordResetThrottle(new MovableClock(), 1, Duration.ofHours(1), 2);
        throttle.checkAndRecord("198.51.100.1", SLUG, EMAIL);
        throttle.checkAndRecord("198.51.100.2", SLUG, EMAIL);

        assertThatThrownBy(() -> throttle.checkAndRecord("198.51.100.3", SLUG, EMAIL))
                .isInstanceOf(TooManyRequestsException.class)
                .extracting(PasswordResetThrottleTest::retryAfterSeconds)
                .isEqualTo(Duration.ofHours(1).toSeconds());
    }

    /** The only place the wait is published: the {@code Retry-After} header of the refusal. */
    private static long retryAfterSeconds(Throwable error) {
        return Long.parseLong(((TooManyRequestsException) error).responseHeaders().getFirst("Retry-After"));
    }

    @Test
    void aLeastRecentlyUsedKeyMakesRoomForANewCallerWhileTheMapIsFull() {
        MovableClock clock = new MovableClock();
        PasswordResetThrottle throttle = new PasswordResetThrottle(clock, 3, Duration.ofHours(1), 2);
        throttle.checkAndRecord("198.51.100.1", SLUG, EMAIL);
        clock.advance(Duration.ofSeconds(1));
        throttle.checkAndRecord("198.51.100.2", SLUG, EMAIL);

        assertThatCode(() -> throttle.checkAndRecord("198.51.100.3", SLUG, EMAIL)).doesNotThrowAnyException();
    }

}
