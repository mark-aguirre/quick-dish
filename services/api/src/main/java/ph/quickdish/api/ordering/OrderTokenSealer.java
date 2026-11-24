package ph.quickdish.api.ordering;

import java.security.MessageDigest;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.crypto.AssociatedData;
import ph.quickdish.api.common.crypto.CredentialCipher;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Seals an order's access token for storage and opens it again. The sealed copy exists for one reason: when the
 * response that carried the token was lost, the same checkout request (same key, same content) must be able to return
 * the same token. Nothing else opens it, and the plaintext is never logged.
 *
 * <p>The AES-GCM context is the purpose {@value #PURPOSE}, the restaurant and the order id, so a sealed token copied
 * to another order or restaurant does not decrypt. {@link #open} also checks the result against the SHA-256 stored
 * beside it, so a value that decrypts but does not belong to the order is never returned.
 */
@Component
class OrderTokenSealer {
    static final String PURPOSE = "order-status-token";

    private final CredentialCipher cipher;

    OrderTokenSealer(CredentialCipher cipher) {
        this.cipher = cipher;
    }

    EncryptedValue seal(String token, TenantId tenant, UUID orderId) {
        return cipher.encrypt(Objects.requireNonNull(token, "token"), context(tenant, orderId));
    }

    /**
     * @param expectedHash the SHA-256 stored with the order
     * @throws ph.quickdish.api.common.crypto.CredentialCipherException when the value was tampered with or belongs to
     *         another restaurant or order
     * @throws IllegalStateException when the decrypted token does not hash to {@code expectedHash}
     */
    String open(EncryptedValue sealed, byte[] expectedHash, TenantId tenant, UUID orderId) {
        String token = cipher.decrypt(sealed, context(tenant, orderId));
        if (!MessageDigest.isEqual(OrderTokens.hash(token), expectedHash)) {
            throw new IllegalStateException("The sealed order token does not match the order's stored hash");
        }
        return token;
    }

    private static AssociatedData context(TenantId tenant, UUID orderId) {
        return AssociatedData.forSubject(PURPOSE, Objects.requireNonNull(tenant, "tenant").value(),
                Objects.requireNonNull(orderId, "orderId"));
    }
}
