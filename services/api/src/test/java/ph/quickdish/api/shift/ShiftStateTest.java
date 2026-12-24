package ph.quickdish.api.shift;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * What a shift row states at each step: open with a float and nothing else, closed with a count, an expected total
 * and their difference, and — only when the difference is beyond tolerance — waiting for a manager.
 */
class ShiftStateTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("11111111-1111-4111-8111-111111111111"));
    private static final UUID CASHIER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID MANAGER = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID REGISTER = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2026, 2, 16);
    private static final Instant OPENED_AT = Instant.parse("2026-02-16T09:00:00Z");
    private static final Instant CLOSED_AT = Instant.parse("2026-02-16T17:00:00Z");

    @Test
    void anOpenShiftStatesItsFloatAndNothingAboutACount() {
        Shift shift = open(200_000);

        assertThat(shift.getStatus()).isEqualTo(ShiftStatus.OPEN);
        assertThat(shift.getOpeningFloatCentavos()).isEqualTo(200_000);
        assertThat(shift.getCountedCentavos()).isNull();
        assertThat(shift.getExpectedCentavos()).isNull();
        assertThat(shift.getVarianceCentavos()).isNull();
        // Nothing is owed on a shift that has not been counted yet.
        assertThat(shift.varianceWaiting()).isFalse();
        assertThat(shift.varianceApproved()).isTrue();
    }

    @Test
    void aCloseRecordsTheCountTheExpectedTotalAndTheirDifference() {
        Shift shift = open(200_000);

        shift.close(CASHIER, 648_000, 650_000, "  short by two notes  ", UUID.randomUUID(), CLOSED_AT);

        assertThat(shift.getStatus()).isEqualTo(ShiftStatus.CLOSED);
        assertThat(shift.getCountedCentavos()).isEqualTo(648_000);
        assertThat(shift.getExpectedCentavos()).isEqualTo(650_000);
        assertThat(shift.getVarianceCentavos()).isEqualTo(-2_000);
        assertThat(shift.getClosedAt()).isEqualTo(CLOSED_AT);
    }

    @Test
    void aVarianceWithinToleranceNeedsNoApprovalAtAll() {
        Shift shift = open(200_000);

        shift.close(CASHIER, 648_000, 650_000, null, UUID.randomUUID(), CLOSED_AT);

        assertThat(shift.varianceWaiting()).isFalse();
        assertThat(shift.varianceApproved()).isTrue();
        assertThat(shift.getVarianceApprovedAt()).isNull();
    }

    @Test
    void aVarianceBeyondToleranceClosesTheShiftAndThenWaitsForAManager() {
        Shift shift = open(200_000);

        shift.close(CASHIER, 350_000, 650_000, null, UUID.randomUUID(), CLOSED_AT);

        assertThat(shift.getStatus()).isEqualTo(ShiftStatus.CLOSED);
        assertThat(shift.getVarianceCentavos()).isEqualTo(-300_000);
        assertThat(shift.varianceWaiting()).isTrue();
        assertThat(shift.varianceApproved()).isFalse();

        shift.approveVariance(MANAGER, CLOSED_AT.plusSeconds(600));

        assertThat(shift.getVarianceApprovedBy()).isEqualTo(MANAGER);
        assertThat(shift.varianceWaiting()).isFalse();
        assertThat(shift.varianceApproved()).isTrue();
        // The approval reviews the figure; it never changes it.
        assertThat(shift.getVarianceCentavos()).isEqualTo(-300_000);
    }

    @Test
    void anOverIsTreatedExactlyLikeAShortOfTheSameSize() {
        Shift over = open(0);
        over.close(CASHIER, 950_000, 650_000, null, UUID.randomUUID(), CLOSED_AT);

        assertThat(over.getVarianceCentavos()).isEqualTo(300_000);
        assertThat(over.varianceWaiting()).isTrue();
    }

    private static Shift open(long openingFloatCentavos) {
        return Shift.open(TENANT, REGISTER, BUSINESS_DATE, CASHIER, openingFloatCentavos, UUID.randomUUID(),
                OPENED_AT);
    }
}
