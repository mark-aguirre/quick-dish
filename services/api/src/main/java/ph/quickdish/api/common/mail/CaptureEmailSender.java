package ph.quickdish.api.common.mail;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Keeps the last messages in memory instead of sending them, so a test can assert on a real template's output and
 * the end-to-end suite can click a real invitation link. Nothing leaves the process.
 *
 * <p>It holds recipients and credential links, so like {@link LogEmailSender} it is gated twice: the property has
 * to say {@code capture}, and only the {@code test} or {@code local-e2e} profile may be active, never
 * {@code prod} or {@code production}.
 */
@Component
@Profile("(test | local-e2e) & !prod & !production")
@ConditionalOnProperty(name = "quickdish.mail.sender", havingValue = EmailProperties.CAPTURE)
public class CaptureEmailSender implements EmailSender {

    private static final int CAPACITY = 50;

    private final Deque<EmailMessage> messages = new ArrayDeque<>(CAPACITY);

    @Override
    public synchronized void send(EmailMessage message) {
        if (messages.size() == CAPACITY) {
            messages.removeLast();
        }
        messages.addFirst(message);
    }

    /** Every captured message for one recipient, newest first. */
    public synchronized List<EmailMessage> recent(String recipient) {
        return messages.stream().filter(message -> message.to().equalsIgnoreCase(recipient)).toList();
    }

    /** The newest captured message for one recipient. */
    public synchronized Optional<EmailMessage> last(String recipient) {
        return recent(recipient).stream().findFirst();
    }

    /** Every captured message, newest first. */
    public synchronized List<EmailMessage> all() {
        return List.copyOf(messages);
    }

    public synchronized void clear() {
        messages.clear();
    }
}
