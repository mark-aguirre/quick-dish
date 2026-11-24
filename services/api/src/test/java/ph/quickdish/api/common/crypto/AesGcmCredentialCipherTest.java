package ph.quickdish.api.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AesGcmCredentialCipherTest {

    private static final String SECRET = "sk_test_ExampleSecretValue1234567890";
    private final UUID restaurantId = UUID.randomUUID();
    private final AssociatedData context = AssociatedData.of("paymongo-secret-key", restaurantId, "TEST");

    private static byte[] randomKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return key;
    }

    private static String encoded(byte[] key) {
        return Base64.getEncoder().encodeToString(key);
    }

    private AesGcmCredentialCipher cipher() {
        return new AesGcmCredentialCipher(Map.of(1, randomKey()));
    }

    @Test
    void decryptsWhatItEncrypted() {
        AesGcmCredentialCipher cipher = cipher();

        EncryptedValue encrypted = cipher.encrypt(SECRET, context);

        assertThat(cipher.decrypt(encrypted, context)).isEqualTo(SECRET);
        assertThat(encrypted.keyVersion()).isEqualTo(1);
        assertThat(encrypted.nonce()).hasSize(12);
    }

    @Test
    void encryptingTheSameValueTwiceGivesDifferentNonceAndCiphertext() {
        AesGcmCredentialCipher cipher = cipher();

        EncryptedValue first = cipher.encrypt(SECRET, context);
        EncryptedValue second = cipher.encrypt(SECRET, context);

        assertThat(first.nonce()).isNotEqualTo(second.nonce());
        assertThat(first.ciphertext()).isNotEqualTo(second.ciphertext());
        assertThat(cipher.decrypt(first, context)).isEqualTo(cipher.decrypt(second, context));
    }

    @Test
    void ciphertextDoesNotContainThePlaintext() {
        EncryptedValue encrypted = cipher().encrypt(SECRET, context);

        assertThat(new String(encrypted.ciphertext(), StandardCharsets.ISO_8859_1))
                .doesNotContain("sk_test_");
        assertThat(encrypted.toString()).doesNotContain("sk_test_").doesNotContain(SECRET);
    }

    @Test
    void tamperedCiphertextIsRejected() {
        AesGcmCredentialCipher cipher = cipher();
        EncryptedValue encrypted = cipher.encrypt(SECRET, context);
        byte[] tampered = encrypted.ciphertext();
        tampered[0] ^= 0x01;

        assertThatThrownBy(() -> cipher.decrypt(
                new EncryptedValue(encrypted.keyVersion(), encrypted.nonce(), tampered), context))
                .isInstanceOf(CredentialCipherException.class)
                .hasMessageNotContaining(SECRET);
    }

    @Test
    void tamperedAuthenticationTagIsRejected() {
        AesGcmCredentialCipher cipher = cipher();
        EncryptedValue encrypted = cipher.encrypt(SECRET, context);
        byte[] tampered = encrypted.ciphertext();
        tampered[tampered.length - 1] ^= 0x01;

        assertThatThrownBy(() -> cipher.decrypt(
                new EncryptedValue(encrypted.keyVersion(), encrypted.nonce(), tampered), context))
                .isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void tamperedNonceIsRejected() {
        AesGcmCredentialCipher cipher = cipher();
        EncryptedValue encrypted = cipher.encrypt(SECRET, context);
        byte[] nonce = encrypted.nonce();
        nonce[0] ^= 0x01;

        assertThatThrownBy(() -> cipher.decrypt(
                new EncryptedValue(encrypted.keyVersion(), nonce, encrypted.ciphertext()), context))
                .isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void malformedNonceLengthIsRejected() {
        AesGcmCredentialCipher cipher = cipher();
        EncryptedValue encrypted = cipher.encrypt(SECRET, context);

        assertThatThrownBy(() -> cipher.decrypt(
                new EncryptedValue(encrypted.keyVersion(), new byte[8], encrypted.ciphertext()), context))
                .isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void ciphertextIsBoundToPurposeRestaurantAndEnvironment() {
        AesGcmCredentialCipher cipher = cipher();
        EncryptedValue encrypted = cipher.encrypt(SECRET, context);

        assertThatThrownBy(() -> cipher.decrypt(encrypted,
                AssociatedData.of("paymongo-webhook-secret", restaurantId, "TEST")))
                .isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> cipher.decrypt(encrypted,
                AssociatedData.of("paymongo-secret-key", UUID.randomUUID(), "TEST")))
                .isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> cipher.decrypt(encrypted,
                AssociatedData.of("paymongo-secret-key", restaurantId, "LIVE")))
                .isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> cipher.decrypt(encrypted,
                AssociatedData.of("paymongo-secret-key", restaurantId, null)))
                .isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void anotherMasterKeyCannotDecrypt() {
        EncryptedValue encrypted = cipher().encrypt(SECRET, context);

        assertThatThrownBy(() -> cipher().decrypt(encrypted, context))
                .isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void rotationEncryptsWithTheNewestKeyAndStillDecryptsOldValues() {
        byte[] v1 = randomKey();
        byte[] v2 = randomKey();
        EncryptedValue old = new AesGcmCredentialCipher(Map.of(1, v1)).encrypt(SECRET, context);

        AesGcmCredentialCipher rotated = new AesGcmCredentialCipher(Map.of(1, v1, 2, v2));
        EncryptedValue fresh = rotated.encrypt(SECRET, context);

        assertThat(old.keyVersion()).isEqualTo(1);
        assertThat(fresh.keyVersion()).isEqualTo(2);
        assertThat(rotated.decrypt(old, context)).isEqualTo(SECRET);
        assertThat(rotated.decrypt(fresh, context)).isEqualTo(SECRET);
    }

    @Test
    void unknownKeyVersionIsRejected() {
        AesGcmCredentialCipher cipher = cipher();
        EncryptedValue encrypted = cipher.encrypt(SECRET, context);

        assertThatThrownBy(() -> cipher.decrypt(
                new EncryptedValue(9, encrypted.nonce(), encrypted.ciphertext()), context))
                .isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void parsesAVersionedKeyringAndEncryptsWithTheHighestVersion() {
        byte[] v1 = randomKey();
        byte[] v3 = randomKey();

        AesGcmCredentialCipher cipher = AesGcmCredentialCipher.parse(
                "1:" + encoded(v1) + ", 3:" + encoded(v3));

        assertThat(cipher.encrypt(SECRET, context).keyVersion()).isEqualTo(3);
        EncryptedValue old = new AesGcmCredentialCipher(Map.of(1, v1)).encrypt(SECRET, context);
        assertThat(cipher.decrypt(old, context)).isEqualTo(SECRET);
    }

    @Test
    void rejectsMissingOrMalformedKeyringWithoutEchoingKeyMaterial() {
        String shortKey = encoded(new byte[16]);
        String valid = encoded(randomKey());

        assertThatThrownBy(() -> AesGcmCredentialCipher.parse(null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("QUICKDISH_CREDENTIAL_MASTER_KEY");
        assertThatThrownBy(() -> AesGcmCredentialCipher.parse("  "))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("QUICKDISH_CREDENTIAL_MASTER_KEY");
        assertThatThrownBy(() -> AesGcmCredentialCipher.parse("1:" + shortKey))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining(shortKey);
        assertThatThrownBy(() -> AesGcmCredentialCipher.parse(valid))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining(valid);
        assertThatThrownBy(() -> AesGcmCredentialCipher.parse("1:not base64 !!"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AesGcmCredentialCipher.parse("0:" + valid))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining(valid);
        assertThatThrownBy(() -> AesGcmCredentialCipher.parse("1:" + valid + ",1:" + encoded(randomKey())))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsUnsafePurposeInAssociatedData() {
        assertThatThrownBy(() -> AssociatedData.of("a|b", restaurantId, "TEST"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AssociatedData.of("", restaurantId, "TEST"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSubjectBindsTheCiphertextToOneRowOfTheSameRestaurant() {
        AesGcmCredentialCipher cipher = cipher();
        UUID tableA = UUID.randomUUID();
        UUID tableB = UUID.randomUUID();
        AssociatedData forA = AssociatedData.forSubject("scene-token", restaurantId, tableA);
        EncryptedValue encrypted = cipher.encrypt("scene", forA);

        assertThat(cipher.decrypt(encrypted, forA)).isEqualTo("scene");
        assertThatThrownBy(() -> cipher.decrypt(encrypted, AssociatedData.forSubject("scene-token", restaurantId, tableB)))
                .isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> cipher.decrypt(encrypted, AssociatedData.of("scene-token", restaurantId, null)))
                .isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> cipher.decrypt(encrypted,
                AssociatedData.forSubject("scene-token", UUID.randomUUID(), tableA)))
                .isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void contextsWithoutASubjectKeepTheirOriginalCanonicalForm() {
        AssociatedData context = AssociatedData.of("paymongo-secret-key", restaurantId, "TEST");

        assertThat(context.subjectId()).isNull();
        assertThat(new String(context.toBytes(), StandardCharsets.UTF_8))
                .isEqualTo("qd-cred-v1|paymongo-secret-key|" + restaurantId + "|TEST");
    }}
