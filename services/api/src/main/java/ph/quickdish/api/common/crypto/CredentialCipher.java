package ph.quickdish.api.common.crypto;

/**
 * Authenticated encryption for secrets that must be recoverable (payment provider keys,
 * webhook secrets, scene tokens). Every call names its {@link AssociatedData}: the ciphertext
 * only decrypts for the same purpose, restaurant and environment it was written for.
 */
public interface CredentialCipher {

    /** Encrypts the plaintext with the newest master key and a fresh random nonce. */
    EncryptedValue encrypt(String plaintext, AssociatedData context);

    /**
     * Decrypts a value written by {@link #encrypt}.
     *
     * @throws CredentialCipherException when the value was tampered with, was written for another
     *         context, or was encrypted with an unknown key version
     */
    String decrypt(EncryptedValue value, AssociatedData context);
}