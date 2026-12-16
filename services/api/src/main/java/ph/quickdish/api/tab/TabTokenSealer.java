package ph.quickdish.api.tab;

import java.security.MessageDigest;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.crypto.AssociatedData;
import ph.quickdish.api.common.crypto.CredentialCipher;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Seals a tab's access token for storage and opens it again, in the same shape and with the same discipline as
 * {@code OrderTokenSealer}. The sealed copy exists for one reason: a diner who opens or joins the same tab again
 * must be handed the same token, so a lost response is recoverable without minting a second capability.
 *
 * <p>The AES-GCM context is the purpose {@value #PURPOSE}, the restaurant and the tab id, so a sealed token copied
 * to another tab or restaurant does not decrypt. {@link #open} also checks the result against the SHA-256 stored
 * beside it, so a value that decrypts but does not belong to the tab is never returned. The plaintext is never
 * logged.
 */
@Component
class TabTokenSealer {

    static final String PURPOSE = "tab-access-token";

    private final CredentialCipher cipher;

    TabTokenSealer(CredentialCipher cipher) {
        this.cipher = cipher;
    }

    EncryptedValue seal(String token, TenantId tenant, UUID tabId) {
        return cipher.encrypt(Objects.requireNonNull(token, "token"), context(tenant, tabId));
    }

    /**
     * @param expectedHash the SHA-256 stored with the tab
     * @throws ph.quickdish.api.common.crypto.CredentialCipherException when the value was tampered with or belongs
     *         to another restaurant or tab
     * @throws IllegalStateException when the decrypted token does not hash to {@code expectedHash}
     */
    String open(EncryptedValue sealed, byte[] expectedHash, TenantId tenant, UUID tabId) {
        String token = cipher.decrypt(sealed, context(tenant, tabId));
        if (!MessageDigest.isEqual(TabTokens.hash(token), expectedHash)) {
            throw new IllegalStateException("The sealed tab token does not match the tab's stored hash");
        }
        return token;
    }

    private static AssociatedData context(TenantId tenant, UUID tabId) {
        return AssociatedData.forSubject(PURPOSE, Objects.requireNonNull(tenant, "tenant").value(),
                Objects.requireNonNull(tabId, "tabId"));
    }
}
