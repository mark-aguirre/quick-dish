package ph.quickdish.api.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The audit window: both ends required, in order, no wider than a quarter and a day, and converted to instants in
 * the restaurant's own zone. The cap is the only thing standing between this screen and a full-table scan of a
 * busy restaurant's whole history, so the boundary is asserted on both sides of it.
 */
class AuditRangeTest {

    private static final LocalDate DAY = LocalDate.of(2026, 3, 1);

    @Test
    void oneDayIsAWindowOfItsOwn() {
        AuditRange range = AuditRange.of(DAY, DAY);

        assertThat(range.from()).isEqualTo(DAY);
        assertThat(range.to()).isEqualTo(DAY);
        // Manila is UTC+8 all year, so a business day starts at 16:00 the previous day in UTC.
        assertThat(range.start().withOffsetSameInstant(ZoneOffset.UTC).toString())
                .isEqualTo("2026-02-28T16:00Z");
        assertThat(range.until().withOffsetSameInstant(ZoneOffset.UTC).toString())
                .isEqualTo("2026-03-01T16:00Z");
    }

    @Test
    void theWindowIsHalfOpenSoTwoAdjacentRangesNeitherOverlapNorLeaveAGap() {
        AuditRange first = AuditRange.of(DAY, DAY);
        AuditRange second = AuditRange.of(DAY.plusDays(1), DAY.plusDays(1));

        assertThat(first.until()).isEqualTo(second.start());
    }

    @Test
    void theWidestAcceptedWindowIsNinetyTwoDaysInclusive() {
        assertThat(AuditRange.MAX_DAYS).isEqualTo(92);

        AuditRange widest = AuditRange.of(DAY, DAY.plusDays(AuditRange.MAX_DAYS - 1));

        assertThat(widest.to()).isEqualTo(DAY.plusDays(91));
        assertThatThrownBy(() -> AuditRange.of(DAY, DAY.plusDays(AuditRange.MAX_DAYS)))
                .isInstanceOfSatisfying(ApiProblemException.class, problem -> {
                    assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(problem.problemCode()).isEqualTo("audit-range-invalid");
                    assertThat(problem.getMessage()).contains("92");
                });
    }

    @Test
    void bothEndsAreRequiredSoAnUnboundedReadCannotBeAskedForByOmission() {
        for (LocalDate[] pair : new LocalDate[][] {{null, DAY}, {DAY, null}, {null, null}}) {
            assertThatThrownBy(() -> AuditRange.of(pair[0], pair[1]))
                    .isInstanceOfSatisfying(ApiProblemException.class, problem -> {
                        assertThat(problem.problemCode()).isEqualTo("audit-range-invalid");
                        assertThat(problem.getMessage()).contains("both required");
                    });
        }
    }

    @Test
    void anEndBeforeItsStartIsRefusedRatherThanSilentlySwapped() {
        assertThatThrownBy(() -> AuditRange.of(DAY, DAY.minusDays(1)))
                .isInstanceOfSatisfying(ApiProblemException.class, problem ->
                        assertThat(problem.getMessage()).contains("must not be after"));
    }
}
