package ph.quickdish.api.common.mail;

import java.util.Properties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/**
 * Binds {@code quickdish.mail.*} and builds the one mail sender a deployment uses.
 *
 * <p>The {@link JavaMailSenderImpl} is built here from our own properties rather than through Spring Boot's
 * {@code spring.mail.*} auto-configuration, so there is one source of truth, one validation routine whose
 * messages name the property, and a startup failure that says "quickdish.mail.host is required" instead of
 * reporting a missing {@code JavaMailSender} bean.
 *
 * <p>A production profile accepts {@code sender=smtp} or {@code sender=resend}, which are the two modes that hand
 * a message to a provider, and nothing else. The {@code log} and {@code capture} senders are also gated by their
 * own profile expressions, so a misconfiguration has to get past two independent guards before a production
 * deployment could quietly stop delivering invitations.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EmailProperties.class)
class EmailConfiguration {

    EmailConfiguration(EmailProperties properties, Environment environment) {
        boolean delivers = EmailProperties.SMTP.equals(properties.sender())
                || EmailProperties.RESEND.equals(properties.sender());
        if (environment.matchesProfiles("prod", "production") && !delivers) {
            throw new IllegalStateException("quickdish.mail.sender must be smtp or resend under a production "
                    + "profile: the log and capture senders deliver nothing, so invitations and password resets "
                    + "would be accepted and never arrive");
        }
    }

    @Bean
    @ConditionalOnProperty(name = "quickdish.mail.sender", havingValue = EmailProperties.SMTP)
    JavaMailSender javaMailSender(EmailProperties properties) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(properties.host());
        sender.setPort(properties.port());
        sender.setDefaultEncoding("UTF-8");
        if (properties.username() != null) {
            sender.setUsername(properties.username());
            sender.setPassword(properties.password());
        }
        Properties mail = sender.getJavaMailProperties();
        mail.put("mail.transport.protocol", "smtp");
        mail.put("mail.smtp.auth", Boolean.toString(properties.username() != null));
        mail.put("mail.smtp.starttls.enable", Boolean.toString(properties.starttls()));
        // With STARTTLS enabled, require it: a server that does not offer it must fail rather than send in the clear.
        mail.put("mail.smtp.starttls.required", Boolean.toString(properties.starttls() && !properties.ssl()));
        mail.put("mail.smtp.ssl.enable", Boolean.toString(properties.ssl()));
        mail.put("mail.smtp.connectiontimeout", Long.toString(properties.connectTimeout().toMillis()));
        mail.put("mail.smtp.timeout", Long.toString(properties.readTimeout().toMillis()));
        mail.put("mail.smtp.writetimeout", Long.toString(properties.writeTimeout().toMillis()));
        return sender;
    }
}
