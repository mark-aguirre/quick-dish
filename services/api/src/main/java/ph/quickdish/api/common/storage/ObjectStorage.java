package ph.quickdish.api.common.storage;

/**
 * Minimal object-store port used by features that keep binary files. It is deliberately limited to what
 * every S3-compatible server supports (put, delete), so the server product behind it can change without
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
}
