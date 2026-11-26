package ph.quickdish.api.common.storage;

import java.io.InputStream;
import java.util.Optional;

/**
 * Minimal object-store port used by features that keep binary files. It is deliberately limited to what
 * every S3-compatible server supports (put, open, delete), so the server product behind it can change without
 * touching a feature. Callers choose the object key; this port never derives or validates a tenant prefix.
 */
public interface ObjectStorage {

    /**
     * Stores the bytes under the key, replacing any existing object.
     *
     * @throws ObjectStorageException when the object could not be stored
     */
    void put(String key, byte[] content, String contentType);

    /**
     * Removes the object. Deleting an object that does not exist is not an error.
     *
     * @throws ObjectStorageException when the store could not be reached or refused the request
     */
    void delete(String key);

    /**
     * Opens the object for reading. The caller must close the stream.
     *
     * @return the object content, or empty when no such object exists
     * @throws ObjectStorageException when the store could not be reached or refused the request
     */
    Optional<InputStream> open(String key);

    /** Performs a bounded metadata call used by readiness. */
    default void checkHealth() {
        // In-memory test adapters are healthy unless they override this method.
    }
}
