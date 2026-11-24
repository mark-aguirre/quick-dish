package ph.quickdish.api.diningtable;

import java.util.Arrays;
import java.util.Objects;

/**
 * A freshly issued scene token: the plaintext that goes into the QR code, and its SHA-256, which is the only thing a
 * public lookup compares. The plaintext is a secret; {@link #toString()} never prints it.
 *
 * @param value the 32-character Base64URL text (192 random bits)
 * @param hash  SHA-256 of {@code value}
 */
public record SceneToken(String value, byte[] hash) {

    public SceneToken {
        Objects.requireNonNull(value, "value");
        hash = Objects.requireNonNull(hash, "hash").clone();
    }

    @Override
    public byte[] hash() {
        return hash.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SceneToken that && value.equals(that.value) && Arrays.equals(hash, that.hash);
    }

    @Override
    public int hashCode() {
        return 31 * value.hashCode() + Arrays.hashCode(hash);
    }

    @Override
    public String toString() {
        return "SceneToken[redacted]";
    }
}
