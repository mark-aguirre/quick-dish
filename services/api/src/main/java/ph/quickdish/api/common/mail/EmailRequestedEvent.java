package ph.quickdish.api.common.mail;

import java.util.Objects;

/**
 * A feature asks for one message to be sent. It is published inside the transaction that created whatever the
 * message is about and delivered by {@link EmailDispatcher} only after that transaction commits.
 *
 * <p>The message body holds a plaintext credential link, so this event is never logged.
 */
public record EmailRequestedEvent(EmailMessage message) {

    public EmailRequestedEvent {
        Objects.requireNonNull(message, "message");
    }

    @Override
    public String toString() {
        return "EmailRequestedEvent[" + message + "]";
    }
}
