package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.web.TooManyRequestsException;

class SignupThrottleTest {

    private static final String CLIENT = "203.0.113.5";
    private final MutableClock clock = new MutableClock(Instant.parse("2030-01-01T00:00:00Z"));

    private SignupThrottle throttle() {
        return new SignupThrottle(clock, 5, Duration.ofHours(1), 100);
    }

    @Test
    void blocksTheSixthAttemptFromOneAddressForTheRemainingWindow() {
        SignupThrottle throttle = throttle();
        for (int i = 0; i < 5; i++) {
            assertThatCode(() -> throttle.checkAndRecord(CLIENT)).doesNotThrowAnyException();
        }

        assertThatThrownBy(() -> throttle.checkAndRecord(CLIENT))
                .isInstanceOfSatisfying(TooManyRequestsException.class, error ->
                        assertThat(error.responseHeaders().getFirst("Retry-After")).isEqualTo("3601"));
    }

    @Test
    void anotherAddressHasItsOwnBudget() {
        SignupThrottle throttle = throttle();
        for (int i = 0; i < 5; i++) {
            throttle.checkAndRecord(CLIENT);
        }

        assertThatCode(() -> throttle.checkAndRecord("203.0.113.6")).doesNotThrowAnyException();
    }

    @Test
    void doesNotEvictABlockedAddressWhenTheBoundedTableIsFull() {
        SignupThrottle throttle = new SignupThrottle(clock, 1, Duration.ofHours(1), 1);
        throttle.checkAndRecord(CLIENT);

        assertThatThrownBy(() -> throttle.checkAndRecord("203.0.113.6"))
                .isInstanceOf(TooManyRequestsException.class);
        assertThatThrownBy(() -> throttle.checkAndRecord(CLIENT))
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void allowsAnotherAttemptAfterTheWindowExpires() {
        SignupThrottle throttle = throttle();
        for (int i = 0; i < 5; i++) {
            throttle.checkAndRecord(CLIENT);
        }
        clock.advance(Duration.ofHours(1));

        assertThatCode(() -> throttle.checkAndRecord(CLIENT)).doesNotThrowAnyException();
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
