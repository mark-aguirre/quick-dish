package ph.quickdish.api.common.mail;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Outgoing-mail settings ({@code quickdish.mail.*}), validated when the application starts so a missing or unsafe
 * value stops the boot instead of turning invitations into silence nobody notices. Messages name the property,
 * never its value, and {@link #toString()} hides the SMTP password.
 *
 * <p>{@code sender} is required and has no default, for the same reason {@code quickdish.payment.environment}
 * has none: a value that decides whether a real-world side effect happens must never be reached by omission.
 *
 * @param sender which implementation sends: {@code smtp}, {@code log} or {@code capture}. The last two cannot
 *        load under a production profile; see {@code EmailConfiguration}
 * @param from the envelope and header sender address; mail providers reject a mismatch with their domain
 * @param fromName the display name shown beside {@code from}
 * @param replyTo where a reply goes, or empty for none
 * @param host SMTP submission host, required with {@code sender=smtp}
 * @param port SMTP submission port; 587 with STARTTLS, 465 with implicit TLS
 * @param username SMTP user, or empty for a relay that needs no credential
 * @param password SMTP password; a secret, so it belongs in the deployment secret store and never in the image
 * @param starttls upgrade a plain submission session to TLS (port 587)
 * @param ssl connect with implicit TLS (port 465)
 * @param connectTimeout how long to wait for the SMTP connection
 * @param readTimeout how long to wait for the server's answers
 * @param writeTimeout how long to wait while writing the message
 */
@ConfigurationProperties("quickdish.mail")
public record EmailProperties(
        String sender,
        String from,
        @DefaultValue("QuickDish") String fromName,
        String replyTo,
        String host,
        @DefaultValue("587") int port,
        String username,
        String password,
        @DefaultValue("true") boolean starttls,
        @DefaultValue("false") boolean ssl,
        @DefaultValue("10s") Duration connectTimeout,
        @DefaultValue("10s") Duration readTimeout,
        @DefaultValue("10s") Duration writeTimeout) {

    /** Sends through a real SMTP server. The only value a production deployment accepts. */
    public static final String SMTP = "smtp";
    /** Writes the whole message, link included, to the log. Local development only. */
    public static final String LOG = "log";
    /** Keeps the message in memory for assertions and the local end-to-end run. */
    public static final String CAPTURE = "capture";

    private static final Duration MAX_TIMEOUT = Duration.ofSeconds(60);
    /** The same shape staff addresses must have: printable ASCII with a dotted domain. */
    private static final Pattern ADDRESS = Pattern.compile(
            "[a-zA-Z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[a-zA-Z0-9!#$%&'*+/=?^_`{|}~-]+)*"
                    + "@[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?"
                    + "(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)+");

    public EmailProperties {
        sender = sender == null ? "" : sender.strip().toLowerCase(Locale.ROOT);
        if (!sender.equals(SMTP) && !sender.equals(LOG) && !sender.equals(CAPTURE)) {
            throw new IllegalArgumentException(
                    "quickdish.mail.sender is required and must be one of smtp, log or capture");
        }
        from = blankToNull(from);
        replyTo = blankToNull(replyTo);
        host = blankToNull(host);
        username = blankToNull(username);
        password = blankToNull(password);
        fromName = blankToNull(fromName) == null ? "QuickDish" : fromName.strip();

        if (from != null && !ADDRESS.matcher(from).matches()) {
            throw new IllegalArgumentException("quickdish.mail.from must be a valid email address");
        }
        if (replyTo != null && !ADDRESS.matcher(replyTo).matches()) {
            throw new IllegalArgumentException("quickdish.mail.reply-to must be empty or a valid email address");
        }
        if (fromName.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("quickdish.mail.from-name must not contain control characters");
        }
        if (sender.equals(SMTP)) {
            if (host == null) {
                throw new IllegalArgumentException("quickdish.mail.host is required when quickdish.mail.sender=smtp");
            }
            if (from == null) {
                throw new IllegalArgumentException("quickdish.mail.from is required when quickdish.mail.sender=smtp");
            }
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("quickdish.mail.port must be between 1 and 65535");
            }
            if (!starttls && !ssl) {
                throw new IllegalArgumentException("one of quickdish.mail.starttls or quickdish.mail.ssl must be "
                        + "true: an unencrypted session would put the SMTP password and every link on the wire");
            }
        }
        requireSaneTimeout(connectTimeout, "quickdish.mail.connect-timeout");
        requireSaneTimeout(readTimeout, "quickdish.mail.read-timeout");
        requireSaneTimeout(writeTimeout, "quickdish.mail.write-timeout");
    }

    /** The address a mail is sent from, falling back to a local-only placeholder for the log and capture senders. */
    public String effectiveFrom() {
        return from == null ? "quickdish@localhost.invalid" : from;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static void requireSaneTimeout(Duration value, String property) {
        if (value == null || value.isZero() || value.isNegative() || value.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalArgumentException(property + " must be a positive duration of at most 60 seconds");
        }
    }

    @Override
    public String toString() {
        return ("EmailProperties[sender=%s, from=%s, fromName=%s, host=%s, port=%d, username=%s, "
                + "password=<redacted>, starttls=%s, ssl=%s]")
                .formatted(sender, from, fromName, host, port, username == null ? "<none>" : "<set>", starttls, ssl);
    }
}
