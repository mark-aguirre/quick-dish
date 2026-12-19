package ph.quickdish.api.privacy;

import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.crypto.AssociatedData;
import ph.quickdish.api.common.crypto.CredentialCipher;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Authenticated encryption for the requester's contact on a data-subject request, with its own purpose and the
 * request's own id as associated data, so a ciphertext cannot be moved between requests or between restaurants and
 * still open.
 *
 * <p>A register about personal data creates personal data, so it gets the same protection as the data it is about.
 */
@Component
class RequesterContactCipher {

    private static final String PURPOSE = "dsr-requester-contact";

    private final CredentialCipher cipher;

    RequesterContactCipher(CredentialCipher cipher) {
        this.cipher = cipher;
    }

    EncryptedValue seal(TenantId tenant, UUID requestId, String contact) {
        return cipher.encrypt(contact, context(tenant, requestId));
    }

    String open(TenantId tenant, UUID requestId, EncryptedValue sealed) {
        return cipher.decrypt(sealed, context(tenant, requestId));
    }

    private static AssociatedData context(TenantId tenant, UUID requestId) {
        return AssociatedData.forSubject(PURPOSE, Objects.requireNonNull(tenant, "tenant").value(),
                Objects.requireNonNull(requestId, "requestId"));
    }
}
