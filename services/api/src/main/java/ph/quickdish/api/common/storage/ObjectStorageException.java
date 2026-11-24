package ph.quickdish.api.common.storage;

/**
 * The object store could not be reached or refused a request. The message is safe to log and never contains the
 * endpoint or credentials; the cause may, so it must not be shown to clients.
 */
public class ObjectStorageException extends RuntimeException {
    public ObjectStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
