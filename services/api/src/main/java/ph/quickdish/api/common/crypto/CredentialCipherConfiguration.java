package ph.quickdish.api.common.crypto;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Builds the application's {@link CredentialCipher} from {@code QUICKDISH_CREDENTIAL_MASTER_KEY}.
 * Startup fails when the key is missing or malformed, so credentials can never be written
 * unencrypted or with a weak key.
 */
@Configuration(proxyBeanMethods = false)
class CredentialCipherConfiguration {

    @Bean
    CredentialCipher credentialCipher(@Value("${quickdish.credential.master-key:}") String masterKey) {
        return AesGcmCredentialCipher.parse(masterKey);
    }
}