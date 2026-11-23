package ph.quickdish.api.common.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM with a fresh random 96-bit nonce per encryption and a versioned master keyring.
 * New values use the highest key version; older versions stay available for decryption so keys
 * can be rotated without re-encrypting everything at once.
 *
 * <p>The keyring is configured as {@code version:base64Key[,version:base64Key...]} where each
 * key is exactly 32 bytes (for example {@code openssl rand -base64 32}).
 */
public final class AesGcmCredentialCipher implements CredentialCipher {

    static final String ENV_NAME = "QUICKDISH_CREDENTIAL_MASTER_KEY";
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int MAX_VERSION = Short.MAX_VALUE;

    private final SecureRandom random = new SecureRandom();
    private final Map<Integer, SecretKeySpec> keys;
    private final int activeVersion;

    /** @param keysByVersion 32-byte AES keys by positive version number; the highest version encrypts */
    public AesGcmCredentialCipher(Map<Integer, byte[]> keysByVersion) {
        Objects.requireNonNull(keysByVersion, "keysByVersion");
        if (keysByVersion.isEmpty()) {
            throw new IllegalArgumentException("At least one master key is required");
        }
        Map<Integer, SecretKeySpec> built = new HashMap<>();
        keysByVersion.forEach((version, key) -> {
            if (version == null || version < 1 || version > MAX_VERSION) {
                throw new IllegalArgumentException("Key version must be between 1 and " + MAX_VERSION);
            }
            if (key == null || key.length != KEY_BYTES) {
                throw new IllegalArgumentException("Master keys must be exactly 32 bytes");
            }
            built.put(version, new SecretKeySpec(key, "AES"));
        });
        this.keys = Map.copyOf(built);
        this.activeVersion = built.keySet().stream().max(Integer::compare).orElseThrow();
    }

    /**
     * Parses the {@code QUICKDISH_CREDENTIAL_MASTER_KEY} value.
     *
     * @throws IllegalStateException when it is missing or malformed; the message never repeats key material
     */
    public static AesGcmCredentialCipher parse(String keyring) {
        if (keyring == null || keyring.isBlank()) {
            throw new IllegalStateException(ENV_NAME + " must be set to 'version:base64Key' "
                    + "(a 32-byte key, for example from 'openssl rand -base64 32')");
        }
        Map<Integer, byte[]> parsed = new HashMap<>();
        for (String entry : keyring.split(",")) {
            int separator = entry.indexOf(':');
            if (separator < 1) {
                throw new IllegalStateException(ENV_NAME + " entries must look like 'version:base64Key'");
            }
            int version = parseVersion(entry.substring(0, separator).strip());
            byte[] key = decodeKey(entry.substring(separator + 1).strip(), version);
            if (parsed.put(version, key) != null) {
                throw new IllegalStateException(ENV_NAME + " lists key version " + version + " more than once");
            }
        }
        try {
            return new AesGcmCredentialCipher(parsed);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(ENV_NAME + " is invalid: " + e.getMessage());
        }
    }

    private static int parseVersion(String text) {
        try {
            int version = Integer.parseInt(text);
            if (version < 1 || version > MAX_VERSION) {
                throw new NumberFormatException();
            }
            return version;
        } catch (NumberFormatException e) {
            throw new IllegalStateException(ENV_NAME + " key versions must be integers from 1 to " + MAX_VERSION);
        }
    }

    private static byte[] decodeKey(String base64, int version) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(ENV_NAME + " key version " + version + " is not valid base64");
        }
        if (key.length != KEY_BYTES) {
            throw new IllegalStateException(ENV_NAME + " key version " + version + " must decode to exactly "
                    + KEY_BYTES + " bytes");
        }
        return key;
    }

    @Override
    public EncryptedValue encrypt(String plaintext, AssociatedData context) {
        Objects.requireNonNull(plaintext, "plaintext");
        Objects.requireNonNull(context, "context");
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keys.get(activeVersion), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(context.toBytes());
            return new EncryptedValue(activeVersion, nonce, cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new CredentialCipherException("Value could not be encrypted", e);
        }
    }

    @Override
    public String decrypt(EncryptedValue value, AssociatedData context) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(context, "context");
        SecretKeySpec key = keys.get(value.keyVersion());
        byte[] nonce = value.nonce();
        if (key == null || nonce.length != NONCE_BYTES) {
            throw new CredentialCipherException("Value could not be decrypted");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(context.toBytes());
            return new String(cipher.doFinal(value.ciphertext()), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            // Deliberately generic: do not reveal whether the tag, nonce or context was wrong.
            throw new CredentialCipherException("Value could not be decrypted");
        }
    }
}