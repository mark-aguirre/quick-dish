package ph.quickdish.api.payment;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Binds and validates {@code quickdish.payment.*} and {@code quickdish.refund.*}; the application refuses to start
 * when either is incomplete or unsafe.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({PaymentProperties.class, RefundProperties.class})
class PaymentConfiguration {
}
