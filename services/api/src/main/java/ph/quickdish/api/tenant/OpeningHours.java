package ph.quickdish.api.tenant;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Opening hours as local clock time, and the rules a published set has to satisfy. Pure logic: no Spring, no
 * database, no HTTP.
 *
 * <p>A window is a weekday plus two minute-of-day marks. The business zone is fixed at Asia/Manila, the same zone
 * the order numbering and the statutory day boundary already use, and "we open at 11" therefore stays 11 whatever
 * happens to offsets. No window crosses midnight: an 18:00-02:00 service is two windows, one closing at
 * {@code 24:00} (minute 1440, midnight at the end of the day) and one opening at {@code 00:00} the next day. That
 * keeps "is the restaurant open now" a same-day lookup and lets the database state the ordering invariant.
 */
public final class OpeningHours {

    /** The one business zone of the product. */
    public static final String TIME_ZONE = "Asia/Manila";

    static final ZoneId ZONE = ZoneId.of(TIME_ZONE);
    /** Midnight at the end of a day, the only accepted closing mark beyond 23:59. */
    static final int END_OF_DAY = 24 * 60;
    static final int MAX_WINDOWS = 14;
    static final int MAX_WINDOWS_A_DAY = 2;

    private static final Pattern CLOCK = Pattern.compile("(2[0-3]|[01][0-9]):([0-5][0-9])");
    private static final String END_OF_DAY_TEXT = "24:00";

    private OpeningHours() {
    }

    /**
     * One opening window.
     *
     * @param dayOfWeek ISO-8601 day of the week, 1 (Monday) to 7 (Sunday)
     * @param opensMinute minutes after local midnight, 0 to 1439
     * @param closesMinute minutes after local midnight, 1 to 1440, always greater than {@code opensMinute}
     */
    public record Window(int dayOfWeek, int opensMinute, int closesMinute) {
    }

    /**
     * Parses an opening mark, {@code HH:MM} from 00:00 to 23:59.
     *
     * @throws IllegalArgumentException when the text is not a local clock time
     */
    static int parseOpeningMinute(String text) {
        return minuteOf(text, false);
    }

    /**
     * Parses a closing mark: {@code HH:MM}, or {@code 24:00} for midnight at the end of the day.
     *
     * @throws IllegalArgumentException when the text is not a local clock time
     */
    static int parseClosingMinute(String text) {
        return minuteOf(text, true);
    }

    /** Formats a minute of day as {@code HH:MM}, with minute 1440 as {@code 24:00}. */
    public static String format(int minuteOfDay) {
        if (minuteOfDay == END_OF_DAY) {
            return END_OF_DAY_TEXT;
        }
        if (minuteOfDay < 0 || minuteOfDay > END_OF_DAY) {
            throw new IllegalArgumentException("A minute of day must be between 0 and 1440");
        }
        return "%02d:%02d".formatted(minuteOfDay / 60, minuteOfDay % 60);
    }

    /**
     * Checks the whole published set and returns it ordered by weekday then opening time. The rules span rows, so
     * only a writer that sees every window can judge them; the database still owns per-row sanity.
     *
     * @throws IllegalArgumentException with a caller-safe message when a window or the set is invalid
     */
    static List<Window> requireValid(List<Window> windows) {
        Objects.requireNonNull(windows, "windows");
        if (windows.size() > MAX_WINDOWS) {
            throw new IllegalArgumentException("Publish at most %d opening windows.".formatted(MAX_WINDOWS));
        }
        for (Window window : windows) {
            if (window.dayOfWeek() < 1 || window.dayOfWeek() > 7) {
                throw new IllegalArgumentException("A window's day must be 1 (Monday) to 7 (Sunday).");
            }
            if (window.opensMinute() < 0 || window.opensMinute() >= END_OF_DAY
                    || window.closesMinute() < 1 || window.closesMinute() > END_OF_DAY) {
                throw new IllegalArgumentException("A window must use local clock times.");
            }
            if (window.closesMinute() <= window.opensMinute()) {
                throw new IllegalArgumentException("A window must close after it opens.");
            }
        }
        List<Window> ordered = new ArrayList<>(windows);
        ordered.sort(Comparator.comparingInt(Window::dayOfWeek).thenComparingInt(Window::opensMinute));
        for (int day = 1; day <= 7; day++) {
            List<Window> ofDay = windowsOfDay(ordered, day);
            if (ofDay.size() > MAX_WINDOWS_A_DAY) {
                throw new IllegalArgumentException("Set at most two opening windows a day.");
            }
            for (int i = 1; i < ofDay.size(); i++) {
                // Touching windows (11:00-14:00 then 14:00-22:00) are allowed; overlapping ones are not.
                if (ofDay.get(i).opensMinute() < ofDay.get(i - 1).closesMinute()) {
                    throw new IllegalArgumentException("Opening hours for one day must not overlap.");
                }
            }
        }
        return List.copyOf(ordered);
    }

    /** Today's windows in Asia/Manila, earliest first. */
    static List<Window> windowsToday(Instant instant, List<Window> windows) {
        return windowsOfDay(windows, dayOfWeek(instant));
    }

    /**
     * Whether any window covers this instant, in Asia/Manila. The opening minute is inside the window and the
     * closing minute is not, so a restaurant that closes at 21:00 is shut at 21:00.
     */
    public static boolean openAt(Instant instant, List<Window> windows) {
        ZonedDateTime local = Objects.requireNonNull(instant, "instant").atZone(ZONE);
        int minute = local.toLocalTime().toSecondOfDay() / 60;
        int day = local.getDayOfWeek().getValue();
        return windows.stream().anyMatch(window -> window.dayOfWeek() == day
                && window.opensMinute() <= minute && minute < window.closesMinute());
    }

    /** The ISO weekday of an instant in Asia/Manila. */
    static int dayOfWeek(Instant instant) {
        return Objects.requireNonNull(instant, "instant").atZone(ZONE).getDayOfWeek().getValue();
    }

    private static List<Window> windowsOfDay(List<Window> windows, int dayOfWeek) {
        return windows.stream()
                .filter(window -> window.dayOfWeek() == dayOfWeek)
                .sorted(Comparator.comparingInt(Window::opensMinute))
                .toList();
    }

    private static int minuteOf(String text, boolean allowEndOfDay) {
        String value = Objects.requireNonNull(text, "text").strip();
        if (allowEndOfDay && END_OF_DAY_TEXT.equals(value)) {
            return END_OF_DAY;
        }
        Matcher matcher = CLOCK.matcher(value);
        if (!matcher.matches()) {
            throw new IllegalArgumentException(allowEndOfDay
                    ? "A closing time must be HH:MM between 00:00 and 24:00."
                    : "An opening time must be HH:MM between 00:00 and 23:59.");
        }
        return LocalTime.of(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)))
                .toSecondOfDay() / 60;
    }
}
