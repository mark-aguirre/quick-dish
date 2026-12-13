package ph.quickdish.api.common.mail;

/**
 * Hands a message to the mail system. Exactly one implementation is active in a deployment, chosen by
 * {@code quickdish.mail.sender}.
 *
 * <p>Callers do not use this type: a feature publishes an {@link EmailRequestedEvent} and
 * {@link EmailDispatcher} delivers it after the transaction commits, so a mail is never sent about a change
 * that rolled back and an SMTP outage never fails an API call.
 */
public interface EmailSender {

    /**
     * Sends one message.
     *
     * @throws EmailDeliveryException when the message could not be handed to the mail system
     */
    void send(EmailMessage message);
}
