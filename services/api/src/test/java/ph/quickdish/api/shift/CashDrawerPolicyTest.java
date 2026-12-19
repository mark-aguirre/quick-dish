package ph.quickdish.api.shift;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * The drawer arithmetic, which is the one calculation every figure on a close and on a read reconciles against.
 * Pure longs and no database, so every term and every sign is one assertion.
 */
class CashDrawerPolicyTest {

    @Test
    void theExpectedTotalIsTheFloatPlusWhatCameInLessWhatWentOut() {
        assertThat(CashDrawerPolicy.expected(200_000, 450_000, 25_000, 10_000, 50_000))
                .isEqualTo(200_000 + 450_000 - 25_000 + 10_000 - 50_000);
    }

    @Test
    void aDrawerThatHandedBackMoreThanItTookIsNegativeRatherThanRefused() {
        assertThat(CashDrawerPolicy.expected(0, 10_000, 90_000, 0, 0)).isEqualTo(-80_000);
    }

    @Test
    void anEmptyShiftExpectsExactlyItsFloat() {
        assertThat(CashDrawerPolicy.expected(200_000, 0, 0, 0, 0)).isEqualTo(200_000);
        assertThat(CashDrawerPolicy.expected(0, 0, 0, 0, 0)).isZero();
    }

    @Test
    void termsThatOverflowFailLoudlyRatherThanWrappingIntoANonsenseTotal() {
        assertThatThrownBy(() -> CashDrawerPolicy.expected(Long.MAX_VALUE, 1, 0, 0, 0))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void theVarianceIsCountedLessExpectedAndCarriesItsSign() {
        assertThat(CashDrawerPolicy.variance(100_000, 100_000)).isZero();
        assertThat(CashDrawerPolicy.variance(105_000, 100_000)).isEqualTo(5_000);
        assertThat(CashDrawerPolicy.variance(95_000, 100_000)).isEqualTo(-5_000);
    }

    @Test
    void toleranceIsSymmetricAndIncludesItsOwnBoundary() {
        assertThat(CashDrawerPolicy.withinTolerance(0)).isTrue();
        assertThat(CashDrawerPolicy.withinTolerance(CashDrawerPolicy.TOLERANCE_CENTAVOS)).isTrue();
        assertThat(CashDrawerPolicy.withinTolerance(-CashDrawerPolicy.TOLERANCE_CENTAVOS)).isTrue();
        assertThat(CashDrawerPolicy.withinTolerance(CashDrawerPolicy.TOLERANCE_CENTAVOS + 1)).isFalse();
        assertThat(CashDrawerPolicy.withinTolerance(-CashDrawerPolicy.TOLERANCE_CENTAVOS - 1)).isFalse();
    }
}
