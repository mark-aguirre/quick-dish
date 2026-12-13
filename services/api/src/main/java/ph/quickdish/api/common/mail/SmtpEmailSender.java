package ph.quickdish.api.common.mail;

import jakarta.mail.internet.MimeMessage;
import java.io.UnsupportedEncodingException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/**
 * Sends through a real SMTP server. Each message is one {@code multipart/alternative} with the plain-text part
 * first and the HTML part second, UTF-8 throughout, so every mail client can show the link.
 *
 * <p>A provider failure becomes an {@link EmailDeliveryException} whose message names the kind and the masked
 * recipient only. The caller is {@link EmailDispatcher}, which runs after the transaction committed, so a failure
 * here never fails an API call.
 */
@Component
@ConditionalOnProperty(name = "quickdish.mail.sender", havingValue = EmailProperties.SMTP)
class SmtpEmailSender implements EmailSender {

    private final JavaMailSender mailSender;
    private final EmailProperties properties;

    SmtpEmailSender(JavaMailSender mailSender, EmailProperties properties) {
        this.mailSender = mailSender;
        this.properties = properties;
    }

    @Override
    public void send(EmailMessage message) {
        try {
            MimeMessage mime = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mime, true, "UTF-8");
            helper.setFrom(properties.effectiveFrom(), properties.fromName());
            if (properties.replyTo() != null) {
                helper.setReplyTo(properties.replyTo());
            }
            helper.setTo(message.to());
            helper.setSubject(message.subject());
            helper.setText(message.textBody(), message.htmlBody());
            mailSender.send(mime);
        } catch (MailException | jakarta.mail.MessagingException | UnsupportedEncodingException e) {
            throw new EmailDeliveryException("SMTP delivery failed kind=%s to=%s"
                    .formatted(message.kind(), message.maskedRecipient()), e);
        }
    }
}
