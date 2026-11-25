package ph.quickdish.api.kitchen;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds {@code quickdish.kitchen.events.*}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(KitchenEventProperties.class)
class KitchenConfiguration {
}
