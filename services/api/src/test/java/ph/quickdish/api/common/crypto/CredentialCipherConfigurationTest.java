package ph.quickdish.api.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class CredentialCipherConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(CredentialCipherConfiguration.class);

    @Test
    void startupFailsWhenTheMasterKeyIsMissingOrBlank() {
        runner.run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("quickdish.credential.master-key=")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void startupFailsWhenTheMasterKeyIsMalformedAndDoesNotRepeatIt() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[8]);

        runner.withPropertyValues("quickdish.credential.master-key=1:" + shortKey).run(context -> {
            assertThat(context).hasFailed();
            Throwable root = context.getStartupFailure();
            while (root.getCause() != null) {
                root = root.getCause();
            }
            assertThat(root.getMessage()).contains("QUICKDISH_CREDENTIAL_MASTER_KEY").doesNotContain(shortKey);
        });
    }

    @Test
    void providesTheCipherWhenTheMasterKeyIsValid() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);

        runner.withPropertyValues("quickdish.credential.master-key=1:" + key)
                .run(context -> assertThat(context).hasSingleBean(CredentialCipher.class));
    }
}
