package ph.quickdish.api.common.storage;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the S3-backed object store from {@code quickdish.storage.*}. The S3 client connects lazily. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StorageProperties.class)
class StorageConfiguration {

    @Bean
    ObjectStorage objectStorage(StorageProperties properties) {
        return new S3ObjectStorage(properties);
    }
}
