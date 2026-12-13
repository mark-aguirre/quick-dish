package ph.quickdish.api.common.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Writes the whole message, recipient and credential link included, to the log at {@code INFO}, so a developer
 * running the stack locally can click an invitation link without an SMTP server.
 *
 * <p>Logging a link is exactly why this sender must never run where real people's mail matters: the link is a
 * single-use credential, and anyone who can read the application log could use it. It is therefore gated twice:
 * the property has to say {@code log}, and no {@code prod} or {@code production} profile may be active.
 */
@Component
@Profile("!prod & !production")
@ConditionalOnProperty(name = "quickdish.mail.sender", havingValue = EmailProperties.LOG)
class LogEmailSender implements EmailSender {

    private static final Logger LOG = LoggerFactory.getLogger(LogEmailSender.class);

    @Override
    public void send(EmailMessage message) {
        LOG.info("""
                Local mail (not sent anywhere)
                  kind:    {}
                  to:      {}
                  subject: {}
                {}""", message.kind(), message.to(), message.subject(), message.textBody());
    }
}
