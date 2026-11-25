package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.payment.PaymentWebhookProperties.Reconciliation;
import ph.quickdish.api.payment.PaymentWebhookProperties.Worker;

class PaymentWebhookPropertiesTest {

    private static Worker worker(int attempts, String initial, String max) {
        return new Worker(20, attempts, Duration.parse(initial), Duration.parse(max));
    }

    @Test
    void backoffDoublesFromTheInitialWaitAndStopsAtTheCap() {
        Worker settings = worker(8, "PT5S", "PT5M");
        assertThat(settings.backoffAfter(1)).isEqualTo(Duration.ofSeconds(5));
        assertThat(settings.backoffAfter(2)).isEqualTo(Duration.ofSeconds(10));
        assertThat(settings.backoffAfter(3)).isEqualTo(Duration.ofSeconds(20));
        assertThat(settings.backoffAfter(7)).isEqualTo(Duration.ofSeconds(300));
        assertThat(settings.backoffAfter(8)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void backoffNeverOverflowsOrExceedsTheCapForAbsurdAttemptCounts() {
        Worker settings = worker(50, "PT5S", "PT5M");
        assertThat(settings.backoffAfter(50)).isEqualTo(Duration.ofMinutes(5));
        assertThat(settings.backoffAfter(1_000_000)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void theDefaultsAreBoundedAndValid() {
        PaymentWebhookProperties defaults = new PaymentWebhookProperties(
                new Worker(20, 8, Duration.ofSeconds(5), Duration.ofMinutes(5)),
                new Reconciliation(100, Duration.ofHours(1), Duration.ofHours(24)));
        assertThat(defaults.worker().maxAttempts()).isEqualTo(8);
        assertThat(defaults.reconciliation().staleAfter()).isEqualTo(Duration.ofHours(24));
    }

    @Test
    void unsafeValuesStopTheStartUp() {
        assertThatThrownBy(() -> new Worker(0, 8, Duration.ofSeconds(5), Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("batch-size");
        assertThatThrownBy(() -> new Worker(20, 0, Duration.ofSeconds(5), Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-attempts");
        assertThatThrownBy(() -> new Worker(20, 51, Duration.ofSeconds(5), Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Worker(20, 8, Duration.ZERO, Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("initial-backoff");
        assertThatThrownBy(() -> new Worker(20, 8, Duration.ofMinutes(10), Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-backoff");
        assertThatThrownBy(() -> new Reconciliation(0, Duration.ofHours(1), Duration.ofHours(24)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Reconciliation(10, Duration.ofHours(-1), Duration.ofHours(24)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("abandoned-after");
        assertThatThrownBy(() -> new Reconciliation(10, Duration.ofHours(1), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("stale-after");
    }
}
