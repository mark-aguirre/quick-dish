package ph.quickdish.api.payment;

import java.util.Objects;

/**
 * A failed attempt to create a hosted checkout. The message is written for logs and is safe to show: it never contains
 * a credential, a provider response body or a customer value, and the exception has no cause and no stack trace for
 * the same reason.
 */
public class PaymentGatewayException extends RuntimeException {

    /** Whether repeating the same request may succeed. */
    public enum Kind {
        /** Timeout, network error, provider 5xx or rate limit, or an unreadable answer: try again later. */
        RETRYABLE,
        /** The provider or our own checks refused: the same request will be refused again until something changes. */
        REJECTED
    }

    private final Kind kind;
    private final String failureCode;

    /**
     * @param kind retryable or rejected
     * @param failureCode a short stable code such as {@code HTTP_401}, {@code TIMEOUT} or {@code NO_CREDENTIALS},
     *        stored with the payment for diagnosis
     * @param message a safe description
     */
    public PaymentGatewayException(Kind kind, String failureCode, String message) {
        super(message, null, false, false);
        this.kind = Objects.requireNonNull(kind, "kind");
        this.failureCode = Objects.requireNonNull(failureCode, "failureCode");
    }

    public Kind kind() {
        return kind;
    }

    public String failureCode() {
        return failureCode;
    }
}
