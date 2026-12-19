package ph.quickdish.api.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.time.BusinessZone;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.tenant.PrivacyProgram;

/**
 * The one piece of arithmetic that decides whether a person's identification is destroyed. Pure instants and a
 * period, no database, so every boundary the floor exists for can be stated to the day.
 */
class PrivacyPolicyTest {

    /** The floor, which is the case the whole anchor argument turns on. */
    private static final int FLOOR = PrivacyProgram.CLAIM_EVIDENCE_MIN_DAYS;

    private static final int FIVE_YEARS = PrivacyProgram.CLAIM_EVIDENCE_DEFAULT_DAYS;

    @Test
    void retentionIsCountedFromTheEndOfTheManilaYearOfSubmission() {
        // A meal eaten on 2 July 2026 Manila time and one eaten on 31 December 2026 are the same taxable year, so
        // both periods start on the same instant: 1 January 2027, Manila.
        assertThat(PrivacyPolicy.fiscalAnchor(manila(2026, 7, 2, 19, 30)))
                .isEqualTo(startOfManilaYear(2027));
        assertThat(PrivacyPolicy.fiscalAnchor(manila(2026, 12, 31, 23, 59)))
                .isEqualTo(startOfManilaYear(2027));
    }

    @Test
    void theAnchorIsTheManilaYearAndNotTheUtcOne() {
        // 23:30 on 31 December 2026 in Manila is still 15:30 UTC on the same day, but a meal at 08:00 on 1
        // January 2027 Manila is 2026-12-31T16:00Z in UTC: a UTC year would anchor it a whole year too early.
        assertThat(PrivacyPolicy.fiscalAnchor(manila(2027, 1, 1, 8, 0)))
                .isEqualTo(startOfManilaYear(2028));
    }

    @Test
    void theFloorClearsTheAssessmentWindowForAMealEatenOnTheLastDayOfTheYear() {
        // The case the 1216-day floor exists for. A claim submitted on 31 December 2026 is anchored to 1 January
        // 2027; the assessment window on taxable year 2026 closes on 15 April 2030. Three years would expire on
        // 31 December 2029, inside the window.
        Instant submittedAt = manila(2026, 12, 31, 20, 0);
        Instant windowCloses = manila(2030, 4, 15, 0, 0);

        assertThat(PrivacyPolicy.eligibleAt(submittedAt, StatutoryClaimStatus.VERIFIED, 1095))
                .isBefore(windowCloses);
        assertThat(PrivacyPolicy.eligibleAt(submittedAt, StatutoryClaimStatus.VERIFIED, FLOOR))
                .isAfterOrEqualTo(windowCloses);
    }

    @Test
    void theFloorClearsTheWindowForTheFirstMealOfTheSameTaxableYearToo() {
        // 1 January 2026 and 31 December 2026 are one taxable year, so they share an anchor and the floor has to
        // clear the same window for both. A leap year sits inside this span, which is what makes 1216 rather than
        // 1201 the safe number.
        assertThat(PrivacyPolicy.eligibleAt(manila(2026, 1, 1, 11, 0), StatutoryClaimStatus.VERIFIED, FLOOR))
                .isAfterOrEqualTo(manila(2030, 4, 15, 0, 0));
    }

    @Test
    void evidenceOfAnUngrantedClaimGoesAfterNinetyDaysWhateverThePeriodIs() {
        Instant submittedAt = manila(2026, 3, 10, 12, 0);

        assertThat(PrivacyPolicy.eligibleAt(submittedAt, StatutoryClaimStatus.REJECTED, FIVE_YEARS))
                .isEqualTo(submittedAt.plus(java.time.Duration.ofDays(90)));
        assertThat(PrivacyPolicy.eligibleAt(submittedAt, StatutoryClaimStatus.CANCELLED, FIVE_YEARS))
                .isEqualTo(submittedAt.plus(java.time.Duration.ofDays(90)));
    }

    @Test
    void aClaimStillWaitingForADecisionIsNeverPurgeable() {
        Instant submittedAt = manila(2015, 1, 1, 12, 0);

        assertThat(PrivacyPolicy.eligibleAt(submittedAt, StatutoryClaimStatus.PENDING, FLOOR)).isNull();
        assertThat(PrivacyPolicy.purgeable(submittedAt, StatutoryClaimStatus.PENDING, FLOOR,
                manila(2030, 1, 1, 12, 0))).isFalse();
    }

    @Test
    void theSubmissionCutoffSelectsExactlyTheClaimsEligibilityWouldSelect() {
        // submittedBefore is eligibleAt solved for the submission instant, so the job's indexed range and the
        // per-claim answer cannot disagree: a claim is selected if and only if it is purgeable.
        Instant now = manila(2032, 6, 15, 3, 0);
        Instant cutoff = PrivacyPolicy.submittedBefore(now, FIVE_YEARS);

        Instant justInside = cutoff.minusSeconds(1);
        Instant justOutside = cutoff;
        assertThat(PrivacyPolicy.purgeable(justInside, StatutoryClaimStatus.VERIFIED, FIVE_YEARS, now)).isTrue();
        assertThat(PrivacyPolicy.purgeable(justOutside, StatutoryClaimStatus.VERIFIED, FIVE_YEARS, now)).isFalse();
    }

    @Test
    void theSubmissionCutoffIsAlwaysTheStartOfAManilaYear() {
        // It has to be: the anchor is a step function of the submission year, so the only instants that can bound
        // it are year boundaries.
        for (int days : new int[] {FLOOR, FIVE_YEARS, PrivacyProgram.MAX_DAYS}) {
            Instant cutoff = PrivacyPolicy.submittedBefore(manila(2035, 9, 1, 0, 0), days);
            ZonedDateTime manila = cutoff.atZone(BusinessZone.ID);
            assertThat(manila.getDayOfYear()).as("cutoff for %d days", days).isEqualTo(1);
            assertThat(manila.getHour()).isZero();
            assertThat(manila.getMinute()).isZero();
        }
    }

    @Test
    void aLongerPeriodNeverSelectsMoreClaimsThanAShorterOne() {
        Instant now = manila(2033, 2, 1, 0, 0);

        assertThat(PrivacyPolicy.submittedBefore(now, PrivacyProgram.MAX_DAYS))
                .isBeforeOrEqualTo(PrivacyPolicy.submittedBefore(now, FIVE_YEARS));
        assertThat(PrivacyPolicy.submittedBefore(now, FIVE_YEARS))
                .isBeforeOrEqualTo(PrivacyPolicy.submittedBefore(now, FLOOR));
    }

    @Test
    void theUngrantedCutoffIsPlainlyNinetyDaysBeforeNow() {
        Instant now = manila(2026, 5, 20, 6, 0);

        assertThat(PrivacyPolicy.ungrantedSubmittedBefore(now))
                .isEqualTo(now.minus(java.time.Duration.ofDays(PrivacyPolicy.UNGRANTED_EVIDENCE_DAYS)));
    }

    private static Instant manila(int year, int month, int day, int hour, int minute) {
        return LocalDateTime.of(year, month, day, hour, minute).atZone(BusinessZone.ID).toInstant();
    }

    private static Instant startOfManilaYear(int year) {
        return LocalDate.of(year, 1, 1).atStartOfDay(BusinessZone.ID).toInstant();
    }
}
