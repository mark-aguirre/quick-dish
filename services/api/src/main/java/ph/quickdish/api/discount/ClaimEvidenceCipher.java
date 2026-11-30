package ph.quickdish.api.discount;

import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.crypto.AssociatedData;
import ph.quickdish.api.common.crypto.CredentialCipher;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;

/** Authenticated encryption for statutory-claim name and identification reference. */
@Component
public class ClaimEvidenceCipher {

    private static final String NAME_PURPOSE = "statutory-claim-evidence-name";
    private static final String ID_PURPOSE = "statutory-claim-evidence-id";

    private final CredentialCipher cipher;

    ClaimEvidenceCipher(CredentialCipher cipher) {
        this.cipher = cipher;
    }

    public SealedEvidence seal(TenantId tenant, UUID claimId, String customerName, String idReference) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(claimId, "claimId");
        return new SealedEvidence(
                cipher.encrypt(customerName, context(NAME_PURPOSE, tenant, claimId)),
                cipher.encrypt(idReference, context(ID_PURPOSE, tenant, claimId)));
    }

    public OpenedEvidence open(TenantId tenant, UUID claimId, EncryptedValue name, EncryptedValue idReference) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(claimId, "claimId");
        return new OpenedEvidence(
                cipher.decrypt(name, context(NAME_PURPOSE, tenant, claimId)),
                cipher.decrypt(idReference, context(ID_PURPOSE, tenant, claimId)));
    }

    public static String mask(String idReference) {
        String value = Objects.requireNonNull(idReference, "idReference").trim();
        int start = Math.max(0, value.length() - 4);
        return "••••" + value.substring(start);
    }

    private static AssociatedData context(String purpose, TenantId tenant, UUID claimId) {
        return AssociatedData.forSubject(purpose, tenant.value(), claimId);
    }

    public record SealedEvidence(EncryptedValue name, EncryptedValue idReference) {
    }

    public record OpenedEvidence(String customerName, String idReference) {
    }
}
