package ph.quickdish.api.shift;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import ph.quickdish.api.common.time.BusinessZone;

/**
 * Which date a Z-read may close, and which instants it covers. Both are pure functions of the cutoff, so every
 * after-midnight case is moved rather than waited for.
 *
 * <p>A restaurant that trades to 01:30 takes its read after midnight and means the previous day, so yesterday is
 * accepted. Capping it at yesterday and requiring it to advance past the last read is what stops a date being
 * chosen to move sales. Between midnight and {@link CashDrawerPolicy#DAY_START} an absent date has no default at
 * all: a 02:10 read that silently took today would lock a whole trading day that has not happened yet, a Z-read is
 * append-only and there is no reopen, so the manager who did exactly what the product asked would lose a day with
 * no way back. Asking costs one dialog.
 */
final class BusinessDay {

    private BusinessDay() {
    }

    /** The Manila date of an instant, which is the business date of every settled peso. */
    static LocalDate of(Instant at) {
        return LocalDateTime.ofInstant(at, BusinessZone.ID).toLocalDate();
    }

    /**
     * The date this read closes.
     *
     * @param requested what the request named, or null when it named none
     * @param cutoffAt the instant the read was taken at
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400 business-date-invalid} for a date that is
     *         neither today nor yesterday, and for an absent date in the small hours
     */
    static LocalDate resolve(LocalDate requested, Instant cutoffAt) {
        LocalDateTime local = LocalDateTime.ofInstant(cutoffAt, BusinessZone.ID);
        LocalDate today = local.toLocalDate();
        LocalDate yesterday = today.minusDays(1);
        if (requested == null) {
            if (local.toLocalTime().isBefore(CashDrawerPolicy.DAY_START)) {
                throw ShiftRules.businessDateRequired(yesterday, today);
            }
            return today;
        }
        if (!requested.equals(today) && !requested.equals(yesterday)) {
            throw ShiftRules.businessDateInvalid("A Z-read closes today (" + today + ") or yesterday ("
                    + yesterday + "). It cannot name any other date.");
        }
        return requested;
    }

    /**
     * Where this read's window opens: the previous read's cutoff, or the restaurant's earliest payment when there
     * is none, or one microsecond before the cutoff for a restaurant that has never taken a payment, whose
     * document then says it had no sales. The chain is what makes two consecutive reads meet with no gap and no
     * overlap.
     *
     * @param previousCutoff the cutoff of the last Z-read of this restaurant, or null when it has taken none
     * @param earliestPayment the instant of its earliest payment, or null when it has taken none
     */
    static Instant windowStart(Instant previousCutoff, Instant earliestPayment, Instant cutoffAt) {
        if (previousCutoff != null) {
            return previousCutoff;
        }
        if (earliestPayment != null && earliestPayment.isBefore(cutoffAt)) {
            return earliestPayment;
        }
        // The stored row states cutoff_at > window_start_at, and a window of no width would be refused by it.
        return cutoffAt.minusNanos(1_000L);
    }
}
