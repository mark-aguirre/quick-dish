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
    /** A corrected value recorded against a claim, which is never the value the claim itself carries. */
    private static final String CORRECTION_PURPOSE = "claim-evidence-correction";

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

    /**
     * Seals one corrected name in place, which is what a rectification does to it: no receipt, report or amount
     * reads the name, and the staff receipt copy reads it live, so re-sealing the column answers the data subject
     * exactly.
     */
    public EncryptedValue sealName(TenantId tenant, UUID claimId, String customerName) {
        return cipher.encrypt(customerName, context(NAME_PURPOSE, requireTenant(tenant), requireClaim(claimId)));
    }

    /** Opens the name alone, for a correction and for the access pack of a claim whose evidence is partly read. */
    public String openName(TenantId tenant, UUID claimId, EncryptedValue name) {
        return cipher.decrypt(name, context(NAME_PURPOSE, requireTenant(tenant), requireClaim(claimId)));
    }

    public String openIdReference(TenantId tenant, UUID claimId, EncryptedValue idReference) {
        return cipher.decrypt(idReference, context(ID_PURPOSE, requireTenant(tenant), requireClaim(claimId)));
    }

    /**
     * Seals a corrected identification number for the annotation table. It is a purpose of its own, so a value
     * recorded as a correction can never be decrypted as though it were the number the counter accepted.
     */
    public EncryptedValue sealCorrection(TenantId tenant, UUID claimId, String value) {
        return cipher.encrypt(value,
                context(CORRECTION_PURPOSE, requireTenant(tenant), requireClaim(claimId)));
    }

    public String openCorrection(TenantId tenant, UUID claimId, EncryptedValue value) {
        return cipher.decrypt(value, context(CORRECTION_PURPOSE, requireTenant(tenant), requireClaim(claimId)));
    }

    private static TenantId requireTenant(TenantId tenant) {
        return Objects.requireNonNull(tenant, "tenant");
    }

    private static UUID requireClaim(UUID claimId) {
        return Objects.requireNonNull(claimId, "claimId");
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
