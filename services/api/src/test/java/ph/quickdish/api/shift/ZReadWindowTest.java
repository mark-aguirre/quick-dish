package ph.quickdish.api.shift;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * Which date a Z-read may close, and which instants it covers. Every instant comes from the caller, so the
 * after-midnight cases are moved rather than waited for.
 */
class ZReadWindowTest {

    /** 22:30 in Manila on 16 February 2026. */
    private static final Instant EVENING = Instant.parse("2026-02-16T14:30:00Z");

    /** 01:30 in Manila on 17 February 2026, which is the night of the 16th still trading. */
    private static final Instant AFTER_MIDNIGHT = Instant.parse("2026-02-16T17:30:00Z");

    @Test
    void anAbsentDateMeansTodayOnceTheBusinessDayHasStarted() {
        assertThat(BusinessDay.resolve(null, EVENING)).isEqualTo(LocalDate.of(2026, 2, 16));
    }

    @Test
    void inTheSmallHoursAnAbsentDateIsRefusedAndBothAcceptableDatesAreNamed() {
        assertThatThrownBy(() -> BusinessDay.resolve(null, AFTER_MIDNIGHT))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("2026-02-16")
                .hasMessageContaining("2026-02-17");
    }

    @Test
    void inTheSmallHoursEitherDateMayBeNamed() {
        assertThat(BusinessDay.resolve(LocalDate.of(2026, 2, 16), AFTER_MIDNIGHT))
                .isEqualTo(LocalDate.of(2026, 2, 16));
        assertThat(BusinessDay.resolve(LocalDate.of(2026, 2, 17), AFTER_MIDNIGHT))
                .isEqualTo(LocalDate.of(2026, 2, 17));
    }

    @Test
    void noOtherDateMayBeNamed() {
        assertThatThrownBy(() -> BusinessDay.resolve(LocalDate.of(2026, 2, 14), EVENING))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("today");
        assertThatThrownBy(() -> BusinessDay.resolve(LocalDate.of(2026, 2, 17), EVENING))
                .isInstanceOf(ApiProblemException.class);
    }

    @Test
    void theWindowChainsFromThePreviousReadsCutoff() {
        Instant previous = Instant.parse("2026-02-15T15:50:00Z");

        assertThat(BusinessDay.windowStart(previous, Instant.parse("2026-01-01T00:00:00Z"), EVENING))
                .isEqualTo(previous);
    }

    @Test
    void theFirstReadOfARestaurantOpensAtItsEarliestPayment() {
        Instant earliest = Instant.parse("2026-01-04T02:15:00Z");

        assertThat(BusinessDay.windowStart(null, earliest, EVENING)).isEqualTo(earliest);
    }

    @Test
    void aRestaurantThatNeverTookAPaymentGetsAWindowOfTheSmallestWidthTheRecordAllows() {
        Instant start = BusinessDay.windowStart(null, null, EVENING);

        assertThat(start).isBefore(EVENING);
        assertThat(start).isEqualTo(EVENING.minusNanos(1_000L));
    }

    @Test
    void theBusinessDateOfAnInstantIsItsManilaDate() {
        assertThat(BusinessDay.of(AFTER_MIDNIGHT)).isEqualTo(LocalDate.of(2026, 2, 17));
        assertThat(BusinessDay.of(EVENING)).isEqualTo(LocalDate.of(2026, 2, 16));
    }
}
