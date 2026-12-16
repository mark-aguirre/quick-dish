package ph.quickdish.api.common.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/**
 * The one MIME message this service produces, read back off a stub {@code JavaMailSender}.
 *
 * <p>The SMTP wire protocol itself is Spring's and Angus's and is tested there; a GreenMail or Mailpit container
 * here would only re-test someone else's code. What is ours is the envelope: one recipient, the configured
 * sender, the optional reply address, both body parts with the plain text first, UTF-8 throughout, and a provider
 * failure that surfaces as an {@link EmailDeliveryException} naming nothing but the kind and a masked address.
 */
class SmtpEmailSenderTest {

    private static final String TOKEN = "A".repeat(43);
    private static final String LINK = "https://app.quickdish.test/invite?code=casa-verde&token=" + TOKEN;
    private static final Duration TEN = Duration.ofSeconds(10);

    /** Captures the message instead of opening a connection. */
    private static final class CapturingMailSender extends JavaMailSenderImpl {
        private final List<MimeMessage> sent = new ArrayList<>();
        private RuntimeException failure;

        @Override
        public void send(MimeMessage... messages) {
            if (failure != null) {
                throw failure;
            }
            sent.addAll(List.of(messages));
        }
    }

    private static EmailProperties properties(String from, String fromName, String replyTo) {
        return new EmailProperties("smtp", from, fromName, replyTo, "smtp.example.test", 587, null, null, true,
                false, null, null, TEN, TEN, TEN);
    }

    private static EmailMessage message() {
        return new EmailMessage("ana@casa-verde.test", "Set up your QuickDish account for Casa Verde",
                "Hi Ana,\nSet your password here:\n" + LINK + "\n",
                "<p>Hi Ana,</p><p><a href=\"" + LINK.replace("&", "&amp;") + "\">Set your password</a></p>",
                EmailKind.STAFF_INVITE);
    }

    @Test
    void oneMessageGoesToOneRecipientFromTheConfiguredSenderWithItsDisplayNameAndReplyAddress() throws Exception {
        CapturingMailSender mailSender = new CapturingMailSender();
        SmtpEmailSender sender = new SmtpEmailSender(mailSender,
                properties("staff@quickdish.test", "QuickDish Staff", "support@quickdish.test"));

        sender.send(message());

        assertThat(mailSender.sent).hasSize(1);
        MimeMessage mime = mailSender.sent.getFirst();
        assertThat(mime.getRecipients(MimeMessage.RecipientType.TO)).containsExactly(
                new InternetAddress("ana@casa-verde.test"));
        assertThat(mime.getRecipients(MimeMessage.RecipientType.CC)).isNull();
        assertThat(mime.getRecipients(MimeMessage.RecipientType.BCC)).isNull();
        assertThat(mime.getFrom()).hasSize(1);
        InternetAddress from = (InternetAddress) mime.getFrom()[0];
        assertThat(from.getAddress()).isEqualTo("staff@quickdish.test");
        assertThat(from.getPersonal()).isEqualTo("QuickDish Staff");
        assertThat(mime.getReplyTo()).containsExactly(new InternetAddress("support@quickdish.test"));
        assertThat(mime.getSubject()).isEqualTo("Set up your QuickDish account for Casa Verde");
    }

    @Test
    void anOptionalReplyAddressIsLeftOutRatherThanSentEmpty() throws Exception {
        CapturingMailSender mailSender = new CapturingMailSender();
        SmtpEmailSender sender = new SmtpEmailSender(mailSender,
                properties("staff@quickdish.test", "QuickDish", null));

        sender.send(message());

        MimeMessage mime = mailSender.sent.getFirst();
        // With no Reply-To header set, JavaMail answers the From address rather than a blank header.
        assertThat(mime.getHeader("Reply-To")).isNull();
        assertThat(((InternetAddress) mime.getFrom()[0]).getAddress()).isEqualTo("staff@quickdish.test");
    }

    @Test
    void bothBodiesTravelAsAnAlternativeWithThePlainTextPartFirstAndUtf8Throughout() throws Exception {
        CapturingMailSender mailSender = new CapturingMailSender();
        SmtpEmailSender sender = new SmtpEmailSender(mailSender,
                properties("staff@quickdish.test", "QuickDish", null));
        EmailMessage original = message();

        sender.send(original);

        Multipart alternative = alternativeOf(asTheTransportSeesIt(mailSender));
        assertThat(alternative.getCount()).isEqualTo(2);
        Part text = alternative.getBodyPart(0);
        Part html = alternative.getBodyPart(1);
        assertThat(text.getContentType().toLowerCase()).startsWith("text/plain").contains("utf-8");
        assertThat(html.getContentType().toLowerCase()).startsWith("text/html").contains("utf-8");
        assertThat(text.getContent()).isEqualTo(original.textBody());
        assertThat(html.getContent()).isEqualTo(original.htmlBody());
    }

    @Test
    void aNonAsciiRestaurantNameSurvivesInTheSubjectAndTheBody() throws Exception {
        CapturingMailSender mailSender = new CapturingMailSender();
        SmtpEmailSender sender = new SmtpEmailSender(mailSender,
                properties("staff@quickdish.test", "QuickDish", null));
        EmailMessage accented = new EmailMessage("nunez@casa-verde.test",
                "Set up your QuickDish account for Café Ñuñez", "Hi Ñoña,\n" + LINK + "\n",
                "<p>Hi Ñoña</p>", EmailKind.STAFF_INVITE);

        sender.send(accented);

        MimeMessage mime = asTheTransportSeesIt(mailSender);
        assertThat(mime.getSubject()).isEqualTo("Set up your QuickDish account for Café Ñuñez");
        assertThat(mime.getHeader("Subject", null)).as("a non-ASCII subject travels encoded, not mangled")
                .contains("=?UTF-8?");
        assertThat(alternativeOf(mime).getBodyPart(0).getContent()).isEqualTo(accented.textBody());
    }

    /**
     * The captured message with its headers written, which is what a transport does before it puts the message on
     * the wire. Content types live in headers, so a tree read before this says {@code text/plain} everywhere.
     */
    private static MimeMessage asTheTransportSeesIt(CapturingMailSender mailSender) throws Exception {
        MimeMessage mime = mailSender.sent.getFirst();
        mime.saveChanges();
        return mime;
    }

    @Test
    void aProviderFailureBecomesADeliveryExceptionThatNamesNoBodySubjectOrToken() {
        CapturingMailSender mailSender = new CapturingMailSender();
        mailSender.failure = new MailSendException("relay denied for ana@casa-verde.test");
        SmtpEmailSender sender = new SmtpEmailSender(mailSender,
                properties("staff@quickdish.test", "QuickDish", null));

        assertThatThrownBy(() -> sender.send(message()))
                .isInstanceOf(EmailDeliveryException.class)
                .hasMessageContaining("STAFF_INVITE")
                .hasMessageContaining("a***@casa-verde.test")
                .hasMessageNotContaining(TOKEN)
                .hasMessageNotContaining("ana@casa-verde.test")
                .hasMessageNotContaining("Set up your QuickDish account")
                .hasCauseInstanceOf(MailSendException.class);
    }

    /** The {@code multipart/alternative} part, wherever the helper nested it. */
    private static Multipart alternativeOf(Part part) throws Exception {
        Multipart found = findAlternative(part);
        if (found == null) {
            throw new IllegalStateException("No multipart/alternative part in " + describe(part, 0));
        }
        return found;
    }

    private static Multipart findAlternative(Part part) throws Exception {
        if (part.getContentType() != null && part.getContentType().toLowerCase().contains("alternative")
                && part.getContent() instanceof Multipart alternative) {
            return alternative;
        }
        if (part.getContent() instanceof Multipart multipart) {
            for (int index = 0; index < multipart.getCount(); index++) {
                Multipart found = findAlternative(multipart.getBodyPart(index));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** The part tree as text, so a structural failure says what the message actually looked like. */
    private static String describe(Part part, int depth) throws Exception {
        StringBuilder text = new StringBuilder("\n" + "  ".repeat(depth) + part.getContentType());
        if (part.getContent() instanceof Multipart multipart) {
            for (int index = 0; index < multipart.getCount(); index++) {
                text.append(describe(multipart.getBodyPart(index), depth + 1));
            }
        }
        return text.toString();
    }
}
