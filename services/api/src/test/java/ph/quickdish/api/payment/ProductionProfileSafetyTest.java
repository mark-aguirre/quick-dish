package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import ph.quickdish.api.payment.testing.LocalE2eSafetyGuard;

class ProductionProfileSafetyTest {
    @Test
    void refusesLocalE2eWithEitherProductionProfile() {
        assertThatThrownBy(() -> LocalE2eSafetyGuard.validate(new String[] {"local-e2e", "prod"}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("local-e2e");
        assertThatThrownBy(() -> LocalE2eSafetyGuard.validate(new String[] {"production", "local-e2e"}))
                .isInstanceOf(IllegalStateException.class);
        assertThatCode(() -> LocalE2eSafetyGuard.validate(new String[] {"local-e2e"})).doesNotThrowAnyException();
    }
}
