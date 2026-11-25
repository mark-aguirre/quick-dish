package ph.quickdish.api.payment;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Testcontainers;
import ph.quickdish.api.payment.WebhookTestSupport.ReleaseRecorder;
import ph.quickdish.api.tenant.PaymentEnvironment;

/** The deployment is configured for TEST payments; see {@link AbstractActiveEnvironmentWebhookIT}. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "quickdish.payment.environment=TEST")
@ActiveProfiles("test")
@Testcontainers
@Import(ActiveTestEnvironmentWebhookIT.Recorders.class)
class ActiveTestEnvironmentWebhookIT extends AbstractActiveEnvironmentWebhookIT {

    @TestConfiguration
    static class Recorders {
        @Bean
        ReleaseRecorder releaseRecorder() {
            return new ReleaseRecorder();
        }
    }

    @Override
    PaymentEnvironment active() {
        return PaymentEnvironment.TEST;
    }
}
