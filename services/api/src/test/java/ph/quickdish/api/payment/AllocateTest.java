package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ph.quickdish.api.discount.RefundCalculator;

/**
 * {@code RefundCalculator.allocate}, the one rounding of the whole refund path, and the two configured bounds that
 * keep its operands inside {@code long}.
 *
 * <p>The exhaustive comparison is against {@link BigDecimal} <em>in the test only</em>: production code holds the
 * design's rule that no refund amount is ever computed with a rational or a floating-point type.
 */
class AllocateTest {

    /** The largest configurable bound, which is also the contract's stated maximum. */
    private static final long BOUND = RefundProperties.ABSOLUTE_AMOUNT_BOUND;

    @Test
    void itIsRoundHalfUpOfTheExactProductForEverySmallTriple() {
        for (long x = 0; x <= 40; x++) {
            for (long d = 1; d <= 40; d++) {
                for (long n = 0; n <= d; n++) {
                    assertThat(RefundCalculator.allocate(x, n, d))
                            .as("allocate(%d, %d, %d)", x, n, d)
                            .isEqualTo(BigDecimal.valueOf(x).multiply(BigDecimal.valueOf(n))
                                    .divide(BigDecimal.valueOf(d), 0, RoundingMode.HALF_UP).longValueExact());
                }
            }
        }
    }

    @Test
    void itIsMonotoneInTheNumeratorAndExactAtBothEnds() {
        long[] amounts = {0, 1, 99, 100, 32_143, 1_234_567, BOUND};
        int[] denominators = {1, 2, 3, 7, 12, 99, 1000};
        for (long x : amounts) {
            for (int d : denominators) {
                assertThat(RefundCalculator.allocate(x, 0, d)).isZero();
                assertThat(RefundCalculator.allocate(x, d, d)).isEqualTo(x);
                long previous = 0;
                for (int n = 0; n <= d; n++) {
                    long allocated = RefundCalculator.allocate(x, n, d);
                    assertThat(allocated).as("allocate(%d, %d, %d) is monotone", x, n, d)
                            .isGreaterThanOrEqualTo(previous);
                    previous = allocated;
                }
            }
        }
    }

    @Test
    void aNonPositiveDenominatorIsRefusedRatherThanDividedBy() {
        assertThatThrownBy(() -> RefundCalculator.allocate(100, 1, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefundCalculator.allocate(100, 1, -3))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------- the asymmetric boundary of the guard

    @Test
    void itSucceedsAtTheConfiguredBoundOnAllThreeOperandsTogether() {
        // The guard's whole purpose: payable and gross both at the bound still multiply inside long.
        assertThat(RefundCalculator.allocate(BOUND, BOUND, BOUND)).isEqualTo(BOUND);
        assertThat(RefundCalculator.allocate(BOUND, BOUND / 2, BOUND)).isEqualTo(BOUND / 2);
    }

    @Test
    void theBoundaryIsAsymmetricAroundTwoToThe31() {
        long justBelow = Integer.MAX_VALUE;
        assertThat(RefundCalculator.allocate(justBelow, justBelow, justBelow)).isEqualTo(justBelow);

        long justAbove = (1L << 31) + 1;
        assertThatThrownBy(() -> RefundCalculator.allocate(justAbove, justAbove, justAbove))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void itOverflowsLoudlyRatherThanWrapping() {
        assertThatThrownBy(() -> RefundCalculator.allocate(Long.MAX_VALUE, 1, 1))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> RefundCalculator.allocate(Long.MAX_VALUE / 2, Long.MAX_VALUE / 2, 3))
                .isInstanceOf(ArithmeticException.class);
    }

    // ------------------------------------------------------------------------------- the refusals around it

    @Test
    void anOrderAboveEitherBoundIsItsOwnRefusalWithNoArithmeticAttempted() {
        assertThat(RefundRules.refundOrderTooLarge().problemCode()).isEqualTo("refund-order-too-large");
        assertThat(RefundRules.refundOrderTooLarge().getMessage())
                .doesNotContain(Long.toString(BOUND))
                .contains("too large to refund");
    }

    @ParameterizedTest
    @ValueSource(longs = {BOUND + 1, BOUND + 100, 10_000_000_000L, Long.MAX_VALUE})
    void aConfiguredBoundAboveTheAbsoluteOneStopsTheBoot(long configured) {
        assertThatThrownBy(() -> properties(configured, BOUND))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.refund.max-order-payable");
        assertThatThrownBy(() -> properties(BOUND, configured))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.refund.max-order-gross");
    }

    @Test
    void theAbsoluteBoundItselfIsAcceptedAndIsTheDefault() {
        assertThat(properties(BOUND, BOUND).maxOrderPayable()).isEqualTo(BOUND);
        assertThat(properties(BOUND, BOUND).maxOrderGross()).isEqualTo(BOUND);
        assertThat(RefundFixtures.properties().maxOrderPayable()).isEqualTo(BOUND);
        assertThat(RefundFixtures.properties().maxOrderGross()).isEqualTo(BOUND);
    }

    @Test
    void aBoundBelowTheProviderMinimumIsAlsoRefused() {
        assertThatThrownBy(() -> properties(99, BOUND)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties(BOUND, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    private static RefundProperties properties(long maxPayable, long maxGross) {
        return new RefundProperties(Duration.ofDays(2), maxPayable, maxGross, Duration.ofSeconds(5),
                Duration.ofMinutes(5), 8, Duration.ofHours(24), Duration.ofSeconds(30),
                RefundProperties.Caps.defaults(), RefundProperties.Reconciliation.defaults(), null, null);
    }
}
