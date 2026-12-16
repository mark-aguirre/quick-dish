package ph.quickdish.api.tab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ph.quickdish.api.discount.ServiceCharge;

/**
 * The arithmetic of one settled bill: the shares sum to the tab's amount due, and their service charges sum to the
 * charge the tab itself carries. Both have to hold by construction rather than by luck, because an owner
 * reconciles the receipts against the bill.
 */
class TabMoneyTest {

    @Test
    @DisplayName("with no service charge a share's amount is its payable")
    void withoutAServiceChargeTheAmountIsThePayable() {
        TabMoney.Priced priced = TabMoney.price(List.of(40_000L, 35_000L, 25_000L), 0);

        assertThat(priced.serviceChargeCentavos()).isZero();
        assertThat(priced.amountDueCentavos()).isEqualTo(100_000);
        assertThat(priced.shares()).extracting(TabMoney.Share::amountDueCentavos)
                .containsExactly(40_000L, 35_000L, 25_000L);
    }

    @ParameterizedTest(name = "the shares sum to the tab at {0} basis points")
    @ValueSource(ints = {0, 500, 1_000, 1_234, ServiceCharge.MAX_RATE_BASIS_POINTS})
    void theSharesAlwaysSumToTheTab(int rateBasisPoints) {
        List<Long> payables = List.of(33_333L, 33_333L, 33_334L, 1L, 0L);

        TabMoney.Priced priced = TabMoney.price(payables, rateBasisPoints);

        long payable = payables.stream().mapToLong(Long::longValue).sum();
        assertThat(priced.serviceChargeCentavos())
                .as("one rounding on the tab's own total, never one per share")
                .isEqualTo(ServiceCharge.on(payable, rateBasisPoints));
        assertThat(priced.shares().stream().mapToLong(TabMoney.Share::serviceChargeCentavos).sum())
                .as("the shares' charges sum to the tab's charge")
                .isEqualTo(priced.serviceChargeCentavos());
        assertThat(priced.shares().stream().mapToLong(TabMoney.Share::amountDueCentavos).sum())
                .as("the shares' amounts sum to the tab's amount due")
                .isEqualTo(priced.amountDueCentavos());
        assertThat(priced.amountDueCentavos())
                .isEqualTo(payable + priced.serviceChargeCentavos());
    }

    @Test
    @DisplayName("an even split of an awkward total still reconciles to the centavo")
    void anEvenSplitOfAnAwkwardTotalReconciles() {
        for (long total = 1; total <= 400; total++) {
            for (int shareCount = 2; shareCount <= 5; shareCount++) {
                List<Long> payables = TabAllocation.even(total, shareCount);

                TabMoney.Priced priced = TabMoney.price(payables, 1_000);

                assertThat(priced.shares().stream().mapToLong(TabMoney.Share::amountDueCentavos).sum())
                        .as("%d centavos over %d shares at 10 percent", total, shareCount)
                        .isEqualTo(priced.amountDueCentavos());
                assertThat(priced.amountDueCentavos())
                        .isEqualTo(total + ServiceCharge.on(total, 1_000));
            }
        }
    }

    @Test
    @DisplayName("a share a promotion covered carries no charge and the rest still sum")
    void aFreeShareCarriesNoCharge() {
        TabMoney.Priced priced = TabMoney.price(List.of(0L, 50_000L), 1_000);

        assertThat(priced.shares().getFirst().serviceChargeCentavos())
                .as("a share that owes nothing is charged nothing")
                .isZero();
        assertThat(priced.shares().stream().mapToLong(TabMoney.Share::amountDueCentavos).sum())
                .isEqualTo(priced.amountDueCentavos());
    }

    @Test
    @DisplayName("a claimed share with a larger payable still reconciles")
    void aClaimedShareWithALargerPayableReconciles() {
        // The statutory option can be worth less than the promotion it displaces, so a claimant's share is
        // sometimes the dearest one. The sum must hold regardless of which way the selection went.
        TabMoney.Priced priced = TabMoney.price(List.of(52_000L, 40_000L, 40_000L, 40_000L), 1_000);

        assertThat(priced.shares().stream().mapToLong(TabMoney.Share::amountDueCentavos).sum())
                .isEqualTo(priced.amountDueCentavos());
    }

    @Test
    void theRunningTotalIsTheNetPlusItsCharge() {
        assertThat(TabMoney.runningAmountDue(100_000, 1_000)).isEqualTo(110_000);
        assertThat(TabMoney.runningAmountDue(0, 1_000)).isZero();
        assertThat(TabMoney.runningAmountDue(100_000, 0)).isEqualTo(100_000);
    }

    @Test
    void refusesWhatIsNotAPlan() {
        assertThatThrownBy(() -> TabMoney.price(List.of(), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TabMoney.price(List.of(-1L), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TabMoney.runningAmountDue(-1, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
