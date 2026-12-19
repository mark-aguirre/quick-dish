package ph.quickdish.api.audit;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.time.BusinessZone;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The window one audit query covers: two inclusive restaurant-local dates and the instants they translate to. Both
 * are required and the span is capped, because the whole trail of a busy restaurant is the one query here that can
 * hurt the database, and an uncapped read would otherwise be the default one.
 *
 * <p>The zone is fixed at {@link BusinessZone}, as it is for reports: an auditor asking about "last Tuesday" means
 * a Manila day, and the window is converted to instants here so the query compares {@code timestamptz} to
 * {@code timestamptz}.
 */
record AuditRange(LocalDate from, LocalDate to) {

    /** A quarter and a day: long enough for an audit period, short enough to stay one index scan. */
    static final int MAX_DAYS = 92;

    AuditRange {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
    }

    /** The range a request asked for, or a {@code 400 audit-range-invalid} naming the bound it broke. */
    static AuditRange of(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw invalid("from and to are both required.");
        }
        if (from.isAfter(to)) {
            throw invalid("from must not be after to.");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw invalid("An audit range may cover at most " + MAX_DAYS + " days. Narrow the range.");
        }
        return new AuditRange(from, to);
    }

    /** The first instant of the first day, in the business zone. */
    OffsetDateTime start() {
        return from.atStartOfDay(BusinessZone.ID).toOffsetDateTime();
    }

    /** The first instant after the last day, so the comparison is a half-open {@code [start, until)}. */
    OffsetDateTime until() {
        return to.plusDays(1).atStartOfDay(BusinessZone.ID).toOffsetDateTime();
    }

    private static ApiProblemException invalid(String detail) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, detail, "audit-range-invalid");
    }
}
