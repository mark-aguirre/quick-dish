package ph.quickdish.api.common.mail;

/**
 * A message could not be handed to the mail system. Thrown by an {@link EmailSender} and caught by
 * {@link EmailDispatcher} and nowhere else: by the time it is thrown the change the mail announces is already
 * committed, so there is nothing for a caller to roll back.
 *
 * <p>Its message names the kind and the masked recipient only, never a body or a token.
 */
public class EmailDeliveryException extends RuntimeException {

    public EmailDeliveryException(String message, Throwable cause) {
        super(message, cause);
    }

    /** A provider that answered and refused: there is no exception underneath, only its answer. */
    public EmailDeliveryException(String message) {
        super(message);
    }
}
