package ph.quickdish.api.payment;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Binds {@code quickdish.payment.webhook.*} and, unless {@code quickdish.payment.webhook.scheduling=false}, switches
 * on the timers of the inbox worker and the reconciliation job. Tests that drive the worker by hand turn the timers
 * off; every deployment leaves them on.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PaymentWebhookProperties.class)
class PaymentWebhookConfiguration {

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(name = "quickdish.payment.webhook.scheduling", havingValue = "true", matchIfMissing = true)
    static class Timers {
    }
}
