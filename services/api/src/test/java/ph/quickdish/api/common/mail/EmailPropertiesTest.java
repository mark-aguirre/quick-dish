package ph.quickdish.api.common.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * Every rejected mail configuration. A value that decides whether a real-world side effect happens must never be
 * reached by omission, and every message has to name the property so an operator can fix it without reading Java.
 */
class EmailPropertiesTest {

    private static final Duration TEN = Duration.ofSeconds(10);

    private static EmailProperties smtp(String from, String replyTo, String host, int port, String username,
            String password, boolean starttls, boolean ssl) {
        return new EmailProperties("smtp", from, "QuickDish", replyTo, host, port, username, password, starttls,
                ssl, null, null, TEN, TEN, TEN);
    }

    private static EmailProperties resend(String from, String apiKey, String baseUrl) {
        return new EmailProperties("resend", from, "QuickDish", null, null, 587, null, null, true, false, apiKey,
                baseUrl, TEN, TEN, TEN);
    }

    private static EmailProperties sender(String value) {
        return new EmailProperties(value, null, "QuickDish", null, null, 587, null, null, true, false, null, null,
                TEN, TEN, TEN);
    }

    @Test
    void theSenderIsRequiredAndIsOneOfFourNames() {
        for (String rejected : new String[] {null, "", "  ", "mailgun", "smtps", "none"}) {
            assertThatThrownBy(() -> sender(rejected))
                    .as("sender=%s", rejected)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("quickdish.mail.sender");
        }
        assertThat(sender("  CAPTURE ").sender()).as("trimmed and lowercased").isEqualTo("capture");
        assertThat(sender("log").sender()).isEqualTo("log");
        assertThat(new EmailProperties(" SMTP ", "staff@quickdish.test", "QuickDish", null, "smtp.example.test",
                587, null, null, true, false, null, null, TEN, TEN, TEN).sender()).isEqualTo("smtp");
        assertThat(resend("staff@quickdish.test", "re_test_key", null).sender()).isEqualTo("resend");
    }

    @Test
    void smtpRequiresAHostAndAFromAddress() {
        assertThatThrownBy(() -> smtp("staff@quickdish.test", null, null, 587, null, null, true, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.mail.host");
        assertThatThrownBy(() -> smtp("  ", null, "smtp.example.test", 587, null, null, true, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.mail.from");
    }

    @Test
    void smtpRefusesToSendInTheClear() {
        assertThatThrownBy(() -> smtp("staff@quickdish.test", null, "smtp.example.test", 25, null, null, false,
                false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.mail.starttls")
                .hasMessageContaining("quickdish.mail.ssl");

        assertThatCode(() -> smtp("staff@quickdish.test", null, "smtp.example.test", 587, null, null, true, false))
                .doesNotThrowAnyException();
        assertThatCode(() -> smtp("staff@quickdish.test", null, "smtp.example.test", 465, null, null, false, true))
                .doesNotThrowAnyException();
    }

    @Test
    void thePortHasToBeAPort() {
        for (int port : new int[] {0, -1, 65536, 99999}) {
            assertThatThrownBy(() -> smtp("staff@quickdish.test", null, "smtp.example.test", port, null, null,
                    true, false))
                    .as("port %d", port)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("quickdish.mail.port");
        }
    }

    @Test
    void addressesAreValidatedAndAHeaderCannotBeInjectedThroughTheDisplayName() {
        assertThatThrownBy(() -> smtp("not-an-address", null, "smtp.example.test", 587, null, null, true, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.mail.from");
        assertThatThrownBy(() -> smtp("staff@quickdish.test", "not-an-address", "smtp.example.test", 587, null,
                null, true, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.mail.reply-to");
        assertThatThrownBy(() -> new EmailProperties("smtp", "staff@quickdish.test", "QuickDish\r\nBcc: x@y.test",
                null, "smtp.example.test", 587, null, null, true, false, null, null, TEN, TEN, TEN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.mail.from-name");
    }

    @Test
    void anEmptyReplyToUsernameAndPasswordMeanNoneRatherThanABlankHeader() {
        EmailProperties properties = smtp("staff@quickdish.test", "   ", "smtp.example.test", 587, " ", " ", true,
                false);

        assertThat(properties.replyTo()).isNull();
        assertThat(properties.username()).isNull();
        assertThat(properties.password()).isNull();
        assertThat(properties.fromName()).isEqualTo("QuickDish");
    }

    @Test
    void everyTimeoutIsAPositiveDurationOfAtMostAMinute() {
        for (Duration rejected : new Duration[] {null, Duration.ZERO, Duration.ofSeconds(-1),
                Duration.ofSeconds(61), Duration.ofMinutes(5)}) {
            assertThatThrownBy(() -> new EmailProperties("log", null, "QuickDish", null, null, 587, null, null,
                    true, false, null, null, rejected, TEN, TEN))
                    .as("connect %s", rejected)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("quickdish.mail.connect-timeout");
            assertThatThrownBy(() -> new EmailProperties("log", null, "QuickDish", null, null, 587, null, null,
                    true, false, null, null, TEN, rejected, TEN))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("quickdish.mail.read-timeout");
            assertThatThrownBy(() -> new EmailProperties("log", null, "QuickDish", null, null, 587, null, null,
                    true, false, null, null, TEN, TEN, rejected))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("quickdish.mail.write-timeout");
        }
    }

    @Test
    void resendRequiresAnApiKeyAndAFromAddressAndNoSmtpSettingsAtAll() {
        assertThatThrownBy(() -> resend("staff@quickdish.test", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.mail.resend-api-key");
        assertThatThrownBy(() -> resend("staff@quickdish.test", "  ", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.mail.resend-api-key");
        assertThatThrownBy(() -> resend(null, "re_test_key", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.mail.from");

        // No host, no TLS flag and no sane port: Resend is reached over HTTPS, so none of that is required.
        assertThatCode(() -> new EmailProperties("resend", "staff@quickdish.test", "QuickDish", null, null, 0,
                null, null, false, false, "re_test_key", null, TEN, TEN, TEN)).doesNotThrowAnyException();
        EmailProperties properties = resend("staff@quickdish.test", "re_test_key", null);
        assertThat(properties.host()).isNull();
        assertThat(properties.effectiveFrom()).isEqualTo("staff@quickdish.test");
    }

    @Test
    void theResendBaseUrlDefaultsToResendAndAcceptsOnlyAnHttpsOriginOrALoopbackStub() {
        assertThat(resend("staff@quickdish.test", "re_test_key", null).resendBaseUrl())
                .isEqualTo("https://api.resend.com");
        assertThat(resend("staff@quickdish.test", "re_test_key", "https://api.resend.com/").resendBaseUrl())
                .as("a trailing slash is trimmed").isEqualTo("https://api.resend.com");
        assertThat(resend("staff@quickdish.test", "re_test_key", "http://localhost:18081").resendBaseUrl())
                .as("a loopback stub, for tests").isEqualTo("http://localhost:18081");

        for (String rejected : new String[] {"http://api.resend.com", "https://api.resend.com/emails",
                "https://key@api.resend.com", "https://api.resend.com?x=1", "not a url", "api.resend.com"}) {
            assertThatThrownBy(() -> resend("staff@quickdish.test", "re_test_key", rejected))
                    .as("base-url=%s", rejected)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("quickdish.mail.resend-base-url");
        }
    }

    @Test
    void theLogAndCaptureSendersNeedNoSmtpSettingsAndFallBackToALocalOnlyFromAddress() {
        assertThat(sender("log").effectiveFrom()).isEqualTo("quickdish@localhost.invalid");
        assertThat(sender("capture").effectiveFrom()).isEqualTo("quickdish@localhost.invalid");
        assertThat(smtp("staff@quickdish.test", null, "smtp.example.test", 587, null, null, true, false)
                .effectiveFrom()).isEqualTo("staff@quickdish.test");
    }

    @Test
    void printingThePropertiesNeverPrintsTheSmtpPasswordOrTheResendApiKey() {
        String printed = smtp("staff@quickdish.test", null, "smtp.example.test", 587, "apikey",
                "super-secret-smtp-password", true, false).toString();

        assertThat(printed).doesNotContain("super-secret-smtp-password").contains("password=<redacted>")
                .contains("username=<set>").contains("smtp.example.test");
        assertThat(smtp("staff@quickdish.test", null, "smtp.example.test", 587, null, null, true, false)
                .toString()).contains("username=<none>");

        String withResend = resend("staff@quickdish.test", "re_super_secret_api_key", null).toString();
        assertThat(withResend).doesNotContain("re_super_secret_api_key").contains("resendApiKey=<redacted>")
                .contains("resendBaseUrl=https://api.resend.com");
    }
}
