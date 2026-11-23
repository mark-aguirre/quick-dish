package ph.quickdish.api.common.crypto;

/** Raised when a value cannot be encrypted or decrypted. The message never contains secret material. */
public class CredentialCipherException extends RuntimeException {

    public CredentialCipherException(String message) {
        super(message);
    }

    public CredentialCipherException(String message, Throwable cause) {
        super(message, cause);
    }
}