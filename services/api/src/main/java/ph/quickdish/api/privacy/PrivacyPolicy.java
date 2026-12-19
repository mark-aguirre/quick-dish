package ph.quickdish.api.privacy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Objects;
import ph.quickdish.api.common.time.BusinessZone;
import ph.quickdish.api.discount.StatutoryClaimStatus;

/**
 * When a claim's evidence may be destroyed. This is the one piece of arithmetic in the program that decides whether
 * a record is deleted, so it is a pure function over instants and a period, testable to the day without a database.
 *
 * <p><strong>Retention is anchored to the end of the Manila calendar year the claim was submitted in</strong>, not
 * to the submission instant: tax periods are years and assessment windows run from a return's filing deadline, so
 * the anchor has to be a fiscal boundary rather than a meal. The anchor alone does not clear the window — 1 January
 * of year + 1 plus three years lands on 31 December of year + 3, and the window on that taxable year closes on 15
 * April of year + 4 — which is why the floor is
 * {@value ph.quickdish.api.tenant.PrivacyProgram#CLAIM_EVIDENCE_MIN_DAYS} days rather than 1095.
 *
 * <p>Evidence of a claim that granted nothing is treated differently and deliberately: a {@code REJECTED} or
 * {@code CANCELLED} claim supports no deduction, so it is not tax evidence at all. It is only the record that
 * somebody asked and was refused, which the type, the mask and the rejection reason state without a name, and it
 * goes after {@value #UNGRANTED_EVIDENCE_DAYS} days. A {@code PENDING} claim is never purgeable: the shortest
 * window is ninety days and the payment-expiry sweep cancels a pending claim within thirty minutes.
 */
public final class PrivacyPolicy {

    /**
     * How long the evidence of a claim that granted no discount is kept. Not configurable: ninety days covers a
     * dispute about a refusal, and a restaurant has no question this would be the answer to.
     */
    public static final int UNGRANTED_EVIDENCE_DAYS = 90;

    /** How far back {@link #submittedBefore} will look for an anchor, which is twice the longest period allowed. */
    private static final int ANCHOR_SEARCH_YEARS = 20;

    private PrivacyPolicy() {
    }

    /**
     * The start of the Manila calendar year after the one the claim was submitted in, which is the instant every
     * retention period for granted evidence is counted from.
     */
    public static Instant fiscalAnchor(Instant submittedAt) {
        Objects.requireNonNull(submittedAt, "submittedAt");
        int year = ZonedDateTime.ofInstant(submittedAt, BusinessZone.ID).getYear();
        return startOfManilaYear(year + 1);
    }

    /**
     * When this claim's evidence becomes purgeable, or null for a claim that can never become purgeable while it
     * stands. It is the date a lawful refusal of a deletion request names, which is what turns that refusal into
     * an answer rather than a no.
     *
     * @param retentionDays the restaurant's own claim-evidence period, already bounded by its settings
     */
    public static Instant eligibleAt(Instant submittedAt, StatutoryClaimStatus status, int retentionDays) {
        Objects.requireNonNull(status, "status");
        return switch (status) {
            case VERIFIED -> fiscalAnchor(submittedAt).plus(Duration.ofDays(retentionDays));
            case REJECTED, CANCELLED -> submittedAt.plus(Duration.ofDays(UNGRANTED_EVIDENCE_DAYS));
            case PENDING -> null;
        };
    }

    /** True when this claim's evidence may be destroyed as of {@code now}. */
    public static boolean purgeable(Instant submittedAt, StatutoryClaimStatus status, int retentionDays,
            Instant now) {
        Instant eligibleAt = eligibleAt(submittedAt, status, retentionDays);
        return eligibleAt != null && !eligibleAt.isAfter(now);
    }

    /**
     * The exclusive upper bound on {@code submitted_at} of a granted claim whose evidence is purgeable as of
     * {@code now}. It is {@link #eligibleAt} solved for the submission instant, so the job's selection is one
     * indexed range scan instead of a per-row calculation in SQL: because the anchor is a step function of the
     * submission year, "anchor(submittedAt) + days is in the past" is exactly "submittedAt is before the latest
     * anchor that is itself more than {@code days} ago".
     */
    public static Instant submittedBefore(Instant now, int retentionDays) {
        Objects.requireNonNull(now, "now");
        Duration period = Duration.ofDays(retentionDays);
        int thisYear = ZonedDateTime.ofInstant(now, BusinessZone.ID).getYear();
        for (int year = thisYear + 1; year > thisYear - ANCHOR_SEARCH_YEARS; year--) {
            Instant anchor = startOfManilaYear(year);
            if (!anchor.plus(period).isAfter(now)) {
                return anchor;
            }
        }
        // Unreachable for any period the settings allow. Returning the oldest anchor selects fewer rows, never
        // more, so the one direction this function may be wrong in is the safe one.
        return startOfManilaYear(thisYear - ANCHOR_SEARCH_YEARS);
    }

    /**
     * The exclusive upper bound on {@code submitted_at} of an ungranted claim whose evidence is purgeable as of
     * {@code now}, which is the plain ninety days: an ungranted claim has no fiscal year to anchor to.
     */
    public static Instant ungrantedSubmittedBefore(Instant now) {
        return Objects.requireNonNull(now, "now").minus(Duration.ofDays(UNGRANTED_EVIDENCE_DAYS));
    }

    private static Instant startOfManilaYear(int year) {
        return LocalDate.of(year, 1, 1).atStartOfDay(BusinessZone.ID).toInstant();
    }
}
