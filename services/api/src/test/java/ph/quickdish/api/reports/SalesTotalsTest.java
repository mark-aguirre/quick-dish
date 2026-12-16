package ph.quickdish.api.reports;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import ph.quickdish.api.reports.ReportViews.SalesTotals;

/** The one arithmetic a reader checks by hand: the days add up to the window, and the average is of both. */
class SalesTotalsTest {

    @Test
    void addingTwoDaysSumsEveryAmountAndRecomputesTheAverage() {
        SalesTotals monday = day(100_000, 2);
        SalesTotals tuesday = day(50_000, 3);

        SalesTotals week = monday.plus(tuesday);

        assertThat(week.grossCentavos()).isEqualTo(150_000);
        assertThat(week.netSalesCentavos()).isEqualTo(150_000);
        assertThat(week.paidOrderCount()).isEqualTo(5);
        assertThat(week.averageOrderValueCentavos()).isEqualTo(30_000);
    }

    @Test
    void summingTheWholeWindowFromItsOwnDaysLeavesNoResidue() {
        SalesTotals totals = SalesTotals.ZERO;
        long expectedNet = 0;
        for (int index = 1; index <= 31; index++) {
            SalesTotals today = day(index * 1_111L, index);
            expectedNet += index * 1_111L;
            totals = totals.plus(today);
        }

        assertThat(totals.netSalesCentavos()).isEqualTo(expectedNet);
        assertThat(totals.paidOrderCount()).isEqualTo(31 * 32 / 2);
    }

    @Test
    void theAverageRoundsHalfUpAndIsZeroWithoutOrders() {
        assertThat(SalesTotals.averageOrderValue(0, 0)).isZero();
        assertThat(SalesTotals.averageOrderValue(100, 0)).isZero();
        assertThat(SalesTotals.averageOrderValue(5, 2)).isEqualTo(3);
        assertThat(SalesTotals.averageOrderValue(4, 3)).isEqualTo(1);
        assertThat(SalesTotals.averageOrderValue(1_000, 3)).isEqualTo(333);
    }

    private static SalesTotals day(long net, long orders) {
        return new SalesTotals(net, 0, 0, 0, 0, 0, net, 0, 0, 0, 0, 0, 0, net, orders,
                SalesTotals.averageOrderValue(net, orders), 0, 0, 0);
    }
}
