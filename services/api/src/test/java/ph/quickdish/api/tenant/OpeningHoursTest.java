package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.tenant.OpeningHours.Window;

/**
 * The time arithmetic and the rules of a published set of opening hours. All of it is pure logic, so none of it
 * needs Spring, a database or HTTP: the business zone is fixed at Asia/Manila and no window crosses midnight.
 */
class OpeningHoursTest {

    private static final Instant FRIDAY_NOON_MANILA = Instant.parse("2026-12-11T04:00:00Z");

    @Test
    void clockTimesRoundTripAndMidnightAtTheEndOfTheDayHasItsOwnSpelling() {
        assertThat(OpeningHours.parseOpeningMinute("00:00")).isZero();
        assertThat(OpeningHours.parseOpeningMinute("11:30")).isEqualTo(690);
        assertThat(OpeningHours.parseOpeningMinute(" 23:59 ")).isEqualTo(1439);
        assertThat(OpeningHours.parseClosingMinute("24:00")).isEqualTo(1440);

        assertThat(OpeningHours.format(0)).isEqualTo("00:00");
        assertThat(OpeningHours.format(690)).isEqualTo("11:30");
        assertThat(OpeningHours.format(1439)).isEqualTo("23:59");
        assertThat(OpeningHours.format(1440)).isEqualTo("24:00");
        for (String text : List.of("00:00", "09:05", "11:30", "23:59")) {
            assertThat(OpeningHours.format(OpeningHours.parseOpeningMinute(text))).isEqualTo(text);
        }
    }

    @Test
    void onlyAClosingTimeMayBeMidnightAtTheEndOfTheDay() {
        assertThatThrownBy(() -> OpeningHours.parseOpeningMinute("24:00"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("00:00 and 23:59");
    }

    @Test
    void textThatIsNotALocalClockTimeIsRefused() {
        for (String text : List.of("", "9:00", "24:01", "25:00", "11:60", "11.00", "11:00:00", "1100", "noon",
                "11:00 PM", "-1:00")) {
            assertThatThrownBy(() -> OpeningHours.parseOpeningMinute(text)).as(text)
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> OpeningHours.parseClosingMinute(text)).as(text)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(OpeningHours.format(1440)).isEqualTo("24:00");
    }

    @Test
    void formatRefusesAMinuteThatIsNotInADay() {
        assertThatThrownBy(() -> OpeningHours.format(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OpeningHours.format(1441)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aValidWeekIsReturnedOrderedByWeekdayThenOpeningTime() {
        List<Window> windows = OpeningHours.requireValid(List.of(
                new Window(3, 17 * 60, 22 * 60),
                new Window(1, 11 * 60, 14 * 60),
                new Window(3, 11 * 60, 14 * 60)));

        assertThat(windows).containsExactly(
                new Window(1, 660, 840),
                new Window(3, 660, 840),
                new Window(3, 1020, 1320));
    }

    @Test
    void aWindowMustCloseAfterItOpens() {
        for (Window window : List.of(new Window(1, 660, 660), new Window(1, 840, 660))) {
            assertThatThrownBy(() -> OpeningHours.requireValid(List.of(window))).as(window.toString())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("A window must close after it opens.");
        }
    }

    @Test
    void aWindowMustNameARealWeekdayAndRealClockTimes() {
        for (Window window : List.of(new Window(0, 660, 840), new Window(8, 660, 840))) {
            assertThatThrownBy(() -> OpeningHours.requireValid(List.of(window))).as(window.toString())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("A window's day must be 1 (Monday) to 7 (Sunday).");
        }
        for (Window window : List.of(new Window(1, -1, 840), new Window(1, 1440, 1441), new Window(1, 0, 1441),
                new Window(1, 0, 0))) {
            assertThatThrownBy(() -> OpeningHours.requireValid(List.of(window))).as(window.toString())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("A window must");
        }
    }

    @Test
    void atMostTwoWindowsADayAndAtMostFourteenInTheWeek() {
        List<Window> threeOnMonday = List.of(
                new Window(1, 480, 600), new Window(1, 660, 840), new Window(1, 1020, 1320));
        assertThatThrownBy(() -> OpeningHours.requireValid(threeOnMonday))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Set at most two opening windows a day.");

        List<Window> fifteen = new java.util.ArrayList<>();
        for (int day = 1; day <= 7; day++) {
            fifteen.add(new Window(day, 660, 840));
            fifteen.add(new Window(day, 1020, 1320));
        }
        assertThat(OpeningHours.requireValid(fifteen)).hasSize(14);
        fifteen.add(new Window(7, 1380, 1440));
        assertThatThrownBy(() -> OpeningHours.requireValid(fifteen))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Publish at most 14 opening windows.");
    }

    @Test
    void windowsOfOneDayMayTouchButMayNotOverlap() {
        assertThat(OpeningHours.requireValid(List.of(
                new Window(1, 660, 840), new Window(1, 840, 1320)))).hasSize(2);

        assertThatThrownBy(() -> OpeningHours.requireValid(List.of(
                new Window(1, 660, 845), new Window(1, 840, 1320))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Opening hours for one day must not overlap.");
        assertThat(OpeningHours.requireValid(List.of(
                new Window(1, 660, 900), new Window(2, 840, 1320)))).as("another day never overlaps").hasSize(2);
    }

    @Test
    void anEmptyWeekIsValidAndPublishesNothing() {
        assertThat(OpeningHours.requireValid(List.of())).isEmpty();
    }

    @Test
    void openAtIncludesTheOpeningMinuteAndExcludesTheClosingOne() {
        // Friday 11:00-21:00 in Manila, read at 11:00, 20:59 and 21:00 local time.
        List<Window> friday = List.of(new Window(5, 11 * 60, 21 * 60));

        assertThat(OpeningHours.openAt(Instant.parse("2026-12-11T03:00:00Z"), friday)).isTrue();
        assertThat(OpeningHours.openAt(Instant.parse("2026-12-11T12:59:00Z"), friday)).isTrue();
        assertThat(OpeningHours.openAt(Instant.parse("2026-12-11T13:00:00Z"), friday)).isFalse();
        assertThat(OpeningHours.openAt(Instant.parse("2026-12-11T02:59:00Z"), friday)).isFalse();
    }

    @Test
    void aWindowClosingAtMidnightCoversTheLastMinuteOfTheDay() {
        List<Window> friday = List.of(new Window(5, 18 * 60, OpeningHours.END_OF_DAY));

        // 23:59 Friday in Manila is 15:59Z the same day.
        assertThat(OpeningHours.openAt(Instant.parse("2026-12-11T15:59:00Z"), friday)).isTrue();
        // 00:00 Saturday is a different day, and no window crosses midnight.
        assertThat(OpeningHours.openAt(Instant.parse("2026-12-11T16:00:00Z"), friday)).isFalse();
    }

    @Test
    void aDayWithNoWindowsIsClosed() {
        assertThat(OpeningHours.openAt(FRIDAY_NOON_MANILA, List.of())).isFalse();
        assertThat(OpeningHours.openAt(FRIDAY_NOON_MANILA, List.of(new Window(6, 0, 1440)))).isFalse();
    }

    @Test
    void theWeekdayAndTodaysWindowsAreReadInManilaNotInUtc() {
        // 16:30Z on a Friday is 00:30 on the Saturday in Manila.
        Instant lateFridayUtc = Instant.parse("2026-12-11T16:30:00Z");

        assertThat(OpeningHours.dayOfWeek(FRIDAY_NOON_MANILA)).isEqualTo(5);
        assertThat(OpeningHours.dayOfWeek(lateFridayUtc)).isEqualTo(6);

        List<Window> week = List.of(new Window(5, 18 * 60, OpeningHours.END_OF_DAY), new Window(6, 0, 2 * 60));
        assertThat(OpeningHours.windowsToday(lateFridayUtc, week)).containsExactly(new Window(6, 0, 120));
        assertThat(OpeningHours.openAt(lateFridayUtc, week)).as("the small hours of Saturday").isTrue();
        assertThat(OpeningHours.windowsToday(FRIDAY_NOON_MANILA, week))
                .containsExactly(new Window(5, 1080, 1440));
    }

    @Test
    void theBusinessZoneIsTheOneTheRestOfTheServiceAlreadyUses() {
        assertThat(OpeningHours.TIME_ZONE).isEqualTo("Asia/Manila");
        assertThat(OpeningHours.ZONE.getId()).isEqualTo("Asia/Manila");
    }
}
