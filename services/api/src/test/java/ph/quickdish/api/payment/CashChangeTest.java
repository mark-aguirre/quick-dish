package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/** The cash arithmetic: change is the tender less the amount due, in exact centavos, inside two bounds. */
class CashChangeTest {

    @Test
    void changeIsTheTenderLessTheAmountDue() {
        assertThat(CashChange.of(34_200, 50_000)).isEqualTo(15_800);
    }

    @Test
    void anExactTenderGivesNoChange() {
        assertThat(CashChange.of(34_200, 34_200)).isZero();
    }

    @Test
    void oneCentavoOverGivesOneCentavoBack() {
        assertThat(CashChange.of(34_200, 34_201)).isEqualTo(1);
    }

    @Test
    void aTenderBelowTheAmountDueIsRefusedWithoutNamingTheDrawer() {
        assertThatThrownBy(() -> CashChange.of(34_200, 34_199))
                .isInstanceOfSatisfying(ApiProblemException.class, problem -> {
                    assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(problem.problemCode()).isEqualTo("cash-tender-invalid");
                    assertThat(problem.getMessage()).isEqualTo("The tender does not cover the PHP 342.00 due.");
                });
    }

    @Test
    void aTenderAtTheChangeCapIsAccepted() {
        assertThat(CashChange.of(34_200, 34_200 + CashChange.MAX_CHANGE_CENTAVOS))
                .isEqualTo(CashChange.MAX_CHANGE_CENTAVOS);
    }

    @Test
    void aTenderOneCentavoAboveTheChangeCapIsRefused() {
        assertThatThrownBy(() -> CashChange.of(34_200, 34_201 + CashChange.MAX_CHANGE_CENTAVOS))
                .isInstanceOfSatisfying(ApiProblemException.class, problem -> {
                    assertThat(problem.problemCode()).isEqualTo("cash-tender-invalid");
                    assertThat(problem.getMessage())
                            .isEqualTo("A tender may be at most PHP 10000.00 above the amount due.");
                });
    }

    @Test
    void aSubjectThatOwesNothingIsNotATenderAtAll() {
        assertThatThrownBy(() -> CashChange.of(0, 10_000))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theTenderBoundsAreTheCommandsAndTheyNameTheField() {
        assertThatThrownBy(() -> new CashTenderCommand(java.util.UUID.randomUUID(), 0, 100))
                .isInstanceOfSatisfying(ApiProblemException.class, problem ->
                        assertThat(problem.problemCode()).isEqualTo("cash-tender-invalid"));
        assertThatThrownBy(() -> new CashTenderCommand(java.util.UUID.randomUUID(),
                CashTenderCommand.MAX_TENDER_CENTAVOS + 1, 100))
                .isInstanceOfSatisfying(ApiProblemException.class, problem ->
                        assertThat(problem.problemCode()).isEqualTo("cash-tender-invalid"));
        assertThatThrownBy(() -> new CashTenderCommand(java.util.UUID.randomUUID(), 100, 0))
                .isInstanceOfSatisfying(ApiProblemException.class, problem ->
                        assertThat(problem.problemCode()).isEqualTo("cash-tender-invalid"));
    }
}
