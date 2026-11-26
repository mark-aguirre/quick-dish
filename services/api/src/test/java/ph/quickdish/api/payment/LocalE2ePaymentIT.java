package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import ph.quickdish.api.payment.testing.TestPaymentCompletionService;

class LocalE2ePaymentIT {
    @Test
    void rejectsAnIncorrectE2eServerSecretBeforeDatabaseAccess() {
        TestPaymentCompletionService service = new TestPaymentCompletionService(null, "correct-secret-value-123456");

        assertThatThrownBy(() -> service.complete("cs_fake_12345678", "wrong-secret"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("secret");
    }
}
