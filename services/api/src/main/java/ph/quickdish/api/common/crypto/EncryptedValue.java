package ph.quickdish.api.common.crypto;

import java.util.Arrays;
import java.util.Objects;

/**
 * An AES-GCM envelope: the master key version, the 96-bit nonce and the ciphertext with its
 * authentication tag. Arrays are copied on the way in and out. {@link #toString()} prints
 * lengths only.
 */
public record EncryptedValue(int keyVersion, byte[] nonce, byte[] ciphertext) {

    public EncryptedValue {
        Objects.requireNonNull(nonce, "nonce");
        Objects.requireNonNull(ciphertext, "ciphertext");
        nonce = nonce.clone();
        ciphertext = ciphertext.clone();
    }

    @Override
    public byte[] nonce() {
        return nonce.clone();
    }

    @Override
    public byte[] ciphertext() {
        return ciphertext.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EncryptedValue that
                && keyVersion == that.keyVersion
                && Arrays.equals(nonce, that.nonce)
                && Arrays.equals(ciphertext, that.ciphertext);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * Integer.hashCode(keyVersion) + Arrays.hashCode(nonce)) + Arrays.hashCode(ciphertext);
    }

    @Override
    public String toString() {
        return "EncryptedValue[keyVersion=%d, nonceBytes=%d, ciphertextBytes=%d]"
                .formatted(keyVersion, nonce.length, ciphertext.length);
    }
}