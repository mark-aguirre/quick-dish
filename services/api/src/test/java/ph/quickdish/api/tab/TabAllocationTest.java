package ph.quickdish.api.tab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The one property every split rests on: the shares sum to the amount exactly, for any count and any weights.
 * Everything else about a bill is a consequence of that, which is why it is tested here with no database, no
 * Spring and no money model around it.
 */
class TabAllocationTest {

    @ParameterizedTest(name = "{0} centavos split evenly sums back exactly")
    @ValueSource(longs = {0, 1, 2, 3, 1_000, 999_999, 100_000_000})
    void evenSplitsSumToTheAmount(long amountCentavos) {
        for (int shareCount = 2; shareCount <= TabRules.MAX_SHARES; shareCount++) {
            List<Long> parts = TabAllocation.even(amountCentavos, shareCount);

            assertThat(parts).as("one part per share").hasSize(shareCount);
            assertThat(parts.stream().mapToLong(Long::longValue).sum())
                    .as("%d centavos over %d shares", amountCentavos, shareCount)
                    .isEqualTo(amountCentavos);
            assertThat(parts).as("no share is negative").allSatisfy(part -> assertThat(part).isNotNegative());
        }
    }

    @Test
    @DisplayName("two shares of an even split never differ by more than a centavo")
    void evenSharesDifferByAtMostOneCentavo() {
        for (long amount = 0; amount <= 500; amount++) {
            for (int shareCount = 2; shareCount <= 7; shareCount++) {
                List<Long> parts = TabAllocation.even(amount, shareCount);
                long smallest = parts.stream().mapToLong(Long::longValue).min().orElseThrow();
                long largest = parts.stream().mapToLong(Long::longValue).max().orElseThrow();

                assertThat(largest - smallest)
                        .as("%d centavos over %d shares", amount, shareCount)
                        .isLessThanOrEqualTo(1);
            }
        }
    }

    @Test
    @DisplayName("a weighted allocation sums exactly and follows the weights")
    void weightedAllocationSumsToTheAmount() {
        List<Long> parts = TabAllocation.weighted(1_000, 1, 2, 3, 4);

        assertThat(parts.stream().mapToLong(Long::longValue).sum()).isEqualTo(1_000);
        assertThat(parts).containsExactly(100L, 200L, 300L, 400L);
    }

    @Test
    @DisplayName("an awkward weighted allocation still sums exactly")
    void weightedAllocationOfAnAwkwardAmountSumsExactly() {
        List<Long> parts = TabAllocation.weighted(1_001, 333, 333, 335);

        assertThat(parts.stream().mapToLong(Long::longValue).sum()).isEqualTo(1_001);
        assertThat(parts).allSatisfy(part -> assertThat(part).isNotNegative());
    }

    @Test
    @DisplayName("weights that are all zero divide the amount evenly rather than losing it")
    void zeroWeightsDivideEvenly() {
        List<Long> parts = TabAllocation.weighted(10, 0, 0, 0, 0);

        assertThat(parts.stream().mapToLong(Long::longValue).sum())
                .as("a charge over shares that are all free is still charged")
                .isEqualTo(10);
    }

    @Test
    void aPortionIsTheShareOfThatIndex() {
        assertThat(TabAllocation.portion(1_000, 0, 3)).isEqualTo(TabAllocation.even(1_000, 3).getFirst());
        assertThat(TabAllocation.portion(1_000, 2, 3)).isEqualTo(TabAllocation.even(1_000, 3).get(2));
    }

    @Test
    void refusesWhatIsNotAnAllocation() {
        assertThatThrownBy(() -> TabAllocation.even(100, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TabAllocation.weighted(-1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TabAllocation.weighted(100, 1, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TabAllocation.weighted(100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TabAllocation.portion(100, 3, 3))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
