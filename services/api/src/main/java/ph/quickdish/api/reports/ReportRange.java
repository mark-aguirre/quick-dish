package ph.quickdish.api.reports;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.time.BusinessZone;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The window one report covers: two inclusive restaurant-local dates and the instants they translate to. Both dates
 * are required and the span is capped, because an aggregate over every order a restaurant ever took is the one way
 * these endpoints could hurt the database, and the uncapped case would otherwise be the default one.
 *
 * <p>The zone is fixed at {@link BusinessZone}: a restaurant, its diners and its staff are all in the Philippines,
 * so "Tuesday's takings" means a Manila day, and the window is converted to instants here so every query compares
 * {@code timestamptz} to {@code timestamptz}.
 */
record ReportRange(LocalDate from, LocalDate to) {

    /** A year and a day, which covers every report an owner asks for and bounds every scan. */
    static final int MAX_DAYS = 366;

    ReportRange {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
    }

    /**
     * The range a request asked for, or a {@code 400} naming what is wrong with it. A missing date never reaches
     * here: the contract declares both required, so the framework refuses that first.
     */
    static ReportRange of(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "from and to are both required.");
        }
        if (from.isAfter(to)) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "from must not be after to.");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST,
                    "A report may cover at most " + MAX_DAYS + " days. Narrow the range.");
        }
        return new ReportRange(from, to);
    }

    /** Days in the range, both ends included. */
    int days() {
        return (int) ChronoUnit.DAYS.between(from, to) + 1;
    }

    /** The first instant of the first day, in the business zone. */
    OffsetDateTime start() {
        return from.atStartOfDay(BusinessZone.ID).toOffsetDateTime();
    }

    /** The first instant after the last day, so every comparison is a half-open {@code [start, until)}. */
    OffsetDateTime until() {
        return to.plusDays(1).atStartOfDay(BusinessZone.ID).toOffsetDateTime();
    }

    /** Every day of the range in order, so a day with no sale is reported as zeros rather than omitted. */
    List<LocalDate> eachDay() {
        List<LocalDate> dates = new ArrayList<>(days());
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            dates.add(day);
        }
        return List.copyOf(dates);
    }

    /** The window as the response states it back, so a stored or shared file carries its own scope. */
    ReportViews.RangeView view() {
        return new ReportViews.RangeView(from, to, BusinessZone.NAME, days());
    }

    /** The {@code from_to} part of an export filename. */
    String filenamePart() {
        return from + "_" + to;
    }
}
