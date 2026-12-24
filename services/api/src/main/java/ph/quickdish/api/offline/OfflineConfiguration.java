package ph.quickdish.api.offline;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds and validates {@code quickdish.offline.*}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OfflineProperties.class)
class OfflineConfiguration {
}
