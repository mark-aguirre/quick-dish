package ph.quickdish.api.common.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

/**
 * Which implementation sends, and the two guards a misconfiguration has to get past.
 *
 * <p>The log sender writes a credential link to the log and the capture sender keeps recipients in memory, so
 * either one running in production would be a quiet security failure and an even quieter delivery failure:
 * invitations would be accepted and never arrive. Each is therefore gated twice — by the property and by its own
 * profile expression — and a production profile refuses anything but the two modes that really deliver, SMTP and
 * Resend, before the context is built.
 */
class MailSenderSelectionTest {

    private static final Duration TEN = Duration.ofSeconds(10);

    private final ApplicationContextRunner contexts = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class))
            .withUserConfiguration(EmailConfiguration.class)
            .withPropertyValues(
                    "quickdish.mail.from=staff@quickdish.test",
                    "quickdish.mail.host=smtp.example.test");

    private static EmailProperties properties(String sender) {
        return new EmailProperties(sender, "staff@quickdish.test", "QuickDish", null, "smtp.example.test", 587,
                null, null, true, false, "re_test_key", null, TEN, TEN, TEN);
    }

    private static MockEnvironment environment(String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        return environment;
    }

    @Test
    void aProductionProfileAcceptsSmtpAndResendAndNothingElse() {
        for (String profile : new String[] {"prod", "production"}) {
            for (String sender : new String[] {EmailProperties.LOG, EmailProperties.CAPTURE}) {
                assertThatThrownBy(() -> new EmailConfiguration(properties(sender), environment(profile)))
                        .as("%s under %s", sender, profile)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("quickdish.mail.sender")
                        .hasMessageContaining("never arrive");
            }
            String activeProfile = profile;
            for (String sender : new String[] {EmailProperties.SMTP, EmailProperties.RESEND}) {
                assertThatCode(() -> new EmailConfiguration(properties(sender), environment(activeProfile)))
                        .as("%s under %s", sender, activeProfile).doesNotThrowAnyException();
            }
        }
    }

    @Test
    void outsideProductionTheLogAndCaptureSendersAreAllowed() {
        for (String sender : new String[] {EmailProperties.SMTP, EmailProperties.RESEND, EmailProperties.LOG,
                EmailProperties.CAPTURE}) {
            assertThatCode(() -> new EmailConfiguration(properties(sender), environment("test")))
                    .as(sender).doesNotThrowAnyException();
            assertThatCode(() -> new EmailConfiguration(properties(sender), environment("local-e2e")))
                    .as(sender).doesNotThrowAnyException();
        }
    }

    @Test
    void neitherLocalSenderCanLoadUnderAProductionProfileEvenWithTheirPropertySet() {
        // The second guard, shown with the first one satisfied: production has chosen SMTP, and the profile
        // expressions alone keep both local senders out of the context.
        contexts.withUserConfiguration(CaptureEmailSender.class, LogEmailSender.class)
                .withPropertyValues("spring.profiles.active=prod", "quickdish.mail.sender=smtp")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(CaptureEmailSender.class);
                    assertThat(context).doesNotHaveBean(LogEmailSender.class);
                });
    }

    @Test
    void aProductionProfileAskedForALocalSenderDoesNotStartAtAll() {
        for (String sender : new String[] {"log", "capture"}) {
            contexts.withUserConfiguration(CaptureEmailSender.class, LogEmailSender.class)
                    .withPropertyValues("spring.profiles.active=production", "quickdish.mail.sender=" + sender)
                    .run(context -> assertThat(context).getFailure().rootCause()
                            .hasMessageContaining("quickdish.mail.sender"));
        }
    }

    @Test
    void theTestProfileWithCaptureWiresTheCaptureSenderAndNothingElse() {
        contexts.withUserConfiguration(CaptureEmailSender.class, LogEmailSender.class)
                .withPropertyValues("spring.profiles.active=test", "quickdish.mail.sender=capture")
                .run(context -> {
                    assertThat(context).hasSingleBean(CaptureEmailSender.class);
                    assertThat(context).doesNotHaveBean(LogEmailSender.class);
                    assertThat(context).doesNotHaveBean("javaMailSender");
                });
    }

    @Test
    void theLogSenderIsWiredOnlyWhenThePropertySaysSo() {
        contexts.withUserConfiguration(CaptureEmailSender.class, LogEmailSender.class)
                .withPropertyValues("spring.profiles.active=local", "quickdish.mail.sender=log")
                .run(context -> {
                    assertThat(context).hasSingleBean(LogEmailSender.class);
                    assertThat(context).doesNotHaveBean(CaptureEmailSender.class);
                });
    }

    @Test
    void smtpBringsItsOwnMailSenderBuiltFromOurOwnProperties() {
        contexts.withUserConfiguration(ResendEmailSender.class)
                .withPropertyValues("spring.profiles.active=prod", "quickdish.mail.sender=smtp")
                .run(context -> {
                    assertThat(context).hasBean("javaMailSender");
                    assertThat(context).doesNotHaveBean(ResendEmailSender.class);
                    assertThat(context.getBean(EmailProperties.class).sender()).isEqualTo("smtp");
                });
    }

    @Test
    void resendBringsItsOwnSenderAndNoSmtpMailSenderAtAll() {
        contexts.withUserConfiguration(ResendEmailSender.class, CaptureEmailSender.class, LogEmailSender.class)
                .withPropertyValues("spring.profiles.active=prod", "quickdish.mail.sender=resend",
                        "quickdish.mail.resend-api-key=re_test_key")
                .run(context -> {
                    assertThat(context).hasSingleBean(ResendEmailSender.class);
                    assertThat(context).doesNotHaveBean("javaMailSender");
                    assertThat(context).doesNotHaveBean(CaptureEmailSender.class);
                    assertThat(context).doesNotHaveBean(LogEmailSender.class);
                    assertThat(context.getBean(EmailProperties.class).resendBaseUrl())
                            .isEqualTo(EmailProperties.DEFAULT_RESEND_BASE_URL);
                });
    }

    @Test
    void resendWithoutItsApiKeyDoesNotStartAtAll() {
        contexts.withUserConfiguration(ResendEmailSender.class)
                .withPropertyValues("spring.profiles.active=production", "quickdish.mail.sender=resend")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("quickdish.mail.resend-api-key"));
    }

    @Test
    void aMissingOrUnknownSenderStopsTheContextWithAMessageNamingTheProperty() {
        contexts.run(context -> assertThat(context).getFailure().rootCause()
                .hasMessageContaining("quickdish.mail.sender")
                .hasMessageContaining("smtp, resend, log or capture"));
        contexts.withPropertyValues("quickdish.mail.sender=mailgun")
                .run(context -> assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("quickdish.mail.sender"));
    }
}
