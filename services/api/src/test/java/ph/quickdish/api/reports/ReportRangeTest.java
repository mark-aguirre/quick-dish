package ph.quickdish.api.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/** What a report window may be, and what the business day it is built from means in instants. */
class ReportRangeTest {

    private static final LocalDate JANUARY_FIRST = LocalDate.of(2026, 1, 1);

    @Test
    void oneDayIsAWholeRestaurantLocalDay() {
        ReportRange range = ReportRange.of(JANUARY_FIRST, JANUARY_FIRST);

        assertThat(range.days()).isEqualTo(1);
        // Manila is UTC+8 with no daylight saving, so a Manila day starts at 16:00 UTC the day before.
        assertThat(range.start().toInstant().toString()).isEqualTo("2025-12-31T16:00:00Z");
        assertThat(range.until().toInstant().toString()).isEqualTo("2026-01-01T16:00:00Z");
        assertThat(range.eachDay()).containsExactly(JANUARY_FIRST);
        assertThat(range.view().timeZone()).isEqualTo("Asia/Manila");
        assertThat(range.filenamePart()).isEqualTo("2026-01-01_2026-01-01");
    }

    @Test
    void everyDayOfTheRangeIsListedSoAQuietDayIsReportedAsZeros() {
        ReportRange range = ReportRange.of(JANUARY_FIRST, JANUARY_FIRST.plusDays(3));

        assertThat(range.days()).isEqualTo(4);
        assertThat(range.eachDay()).containsExactly(JANUARY_FIRST, JANUARY_FIRST.plusDays(1),
                JANUARY_FIRST.plusDays(2), JANUARY_FIRST.plusDays(3));
    }

    @Test
    void aYearAndADayIsTheWidestWindow() {
        assertThat(ReportRange.of(JANUARY_FIRST, JANUARY_FIRST.plusDays(365)).days())
                .isEqualTo(ReportRange.MAX_DAYS);

        assertThatThrownBy(() -> ReportRange.of(JANUARY_FIRST, JANUARY_FIRST.plusDays(366)))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("366 days")
                .extracting(problem -> ((ApiProblemException) problem).status())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void aBackwardsOrIncompleteRangeIsRefused() {
        assertThatThrownBy(() -> ReportRange.of(JANUARY_FIRST.plusDays(1), JANUARY_FIRST))
                .isInstanceOf(ApiProblemException.class)
                .hasMessage("from must not be after to.");
        assertThatThrownBy(() -> ReportRange.of(null, JANUARY_FIRST)).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> ReportRange.of(JANUARY_FIRST, null)).isInstanceOf(ApiProblemException.class);
    }
}
