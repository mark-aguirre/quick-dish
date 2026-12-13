package ph.quickdish.api.common.mail;

import java.util.Objects;

/**
 * One message for one person. There is deliberately no second recipient: every mail this product sends is
 * addressed to one member of one restaurant, and a single recipient makes a partial failure impossible to
 * misread.
 *
 * <p>A body carries a credential link, so {@link #toString()} prints the kind and a masked recipient only. It
 * never prints the subject or either body, which is what keeps a token out of a log line written by accident.
 *
 * @param to the recipient address, already normalized
 * @param subject the subject line
 * @param textBody the plain-text part, which every mail client can show
 * @param htmlBody the HTML alternative
 * @param kind what the message is for
 */
public record EmailMessage(String to, String subject, String textBody, String htmlBody, EmailKind kind) {

    public EmailMessage {
        if (Objects.requireNonNull(to, "to").isBlank()) {
            throw new IllegalArgumentException("A recipient is required");
        }
        if (Objects.requireNonNull(subject, "subject").isBlank()) {
            throw new IllegalArgumentException("A subject is required");
        }
        if (Objects.requireNonNull(textBody, "textBody").isBlank()) {
            throw new IllegalArgumentException("A text body is required");
        }
        Objects.requireNonNull(htmlBody, "htmlBody");
        Objects.requireNonNull(kind, "kind");
    }

    /** The recipient with its local part reduced to one character, for logs: {@code a***@example.com}. */
    public String maskedRecipient() {
        return mask(to);
    }

    /** Masks an address for a log line. An address without an {@code @} is reduced to its first character. */
    public static String mask(String address) {
        if (address == null || address.isBlank()) {
            return "***";
        }
        int at = address.indexOf('@');
        if (at < 1) {
            return address.charAt(0) + "***";
        }
        return address.charAt(0) + "***" + address.substring(at);
    }

    @Override
    public String toString() {
        return "EmailMessage[kind=%s, to=%s, subject=<redacted>, body=<redacted>]"
                .formatted(kind, maskedRecipient());
    }
}
