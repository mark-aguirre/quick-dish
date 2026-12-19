package ph.quickdish.api.privacy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The five states of a request, and the one property the register depends on: a closed request stays closed. The
 * {@code before update} trigger on {@code data_subject_requests} enforces the same thing below the service, and
 * {@code DataSubjectRequestService} answers {@code dsr-state-invalid} above it.
 */
class DataSubjectRequestStateTest {

    @Test
    void theRegisterHasExactlyFiveStatesAndNoReopen() {
        // A sixth state, or a transition back out of a terminal one, is the change that makes the register
        // unauditable, so the set itself is asserted.
        assertThat(Arrays.stream(DataSubjectRequestState.values()).map(Enum::name))
                .containsExactly("RECEIVED", "IDENTITY_VERIFIED", "FULFILLED", "REFUSED", "WITHDRAWN");
    }

    @Test
    void theThreeOutcomesAreTerminalAndTheTwoWorkingStatesAreNot() {
        assertThat(terminal()).containsExactlyInAnyOrder(DataSubjectRequestState.FULFILLED,
                DataSubjectRequestState.REFUSED, DataSubjectRequestState.WITHDRAWN);
        assertThat(open()).containsExactlyInAnyOrder(DataSubjectRequestState.RECEIVED,
                DataSubjectRequestState.IDENTITY_VERIFIED);
    }

    @ParameterizedTest
    @EnumSource(DataSubjectRequestState.class)
    void everyStateIsEitherOpenOrTerminalAndNeverBoth(DataSubjectRequestState state) {
        assertThat(state.isOpen()).isNotEqualTo(state.isTerminal());
    }

    @Test
    void aWithdrawalIsAnOutcomeRatherThanAPauseInTheWorkflow() {
        // It is stored as its own state and audited as a refusal with WITHDRAWN_BY_REQUESTER, because the audit
        // catalog is frozen; what it must never be is a request that can come back to life.
        assertThat(DataSubjectRequestState.WITHDRAWN.isTerminal()).isTrue();
        assertThat(DataSubjectRequestEnums.ReasonCode.WITHDRAWN_BY_REQUESTER).isNotNull();
    }

    private static List<DataSubjectRequestState> terminal() {
        return Arrays.stream(DataSubjectRequestState.values())
                .filter(DataSubjectRequestState::isTerminal)
                .toList();
    }

    private static List<DataSubjectRequestState> open() {
        return Arrays.stream(DataSubjectRequestState.values())
                .filter(DataSubjectRequestState::isOpen)
                .toList();
    }
}
