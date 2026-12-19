package ph.quickdish.api.privacy;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.ClosureOutcome;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.FulfilmentAction;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.ReasonCode;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.RequestChannel;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.RequestKind;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.SubjectKind;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.VerificationMethod;

/**
 * What an administrator may send to the register. Shape and bounds are checked here by bean validation; the rules
 * that span rows — that a fulfilment follows a verification, that a linked claim belongs to this restaurant, that a
 * deletion is outside every statutory period — are checked by {@link DataSubjectRequestService}, which sees the
 * whole request.
 *
 * <p>No body names a state, a due date, the receiving member or a contact mask: all five are decided by the server.
 */
public final class PrivacyRequests {

    /** The service level this register promises, which is QuickDish's own and not a statutory deadline. */
    public static final int SERVICE_LEVEL_DAYS = 15;

    private PrivacyRequests() {
    }

    /**
     * A request as the member who received it records it.
     *
     * @param requesterContact where the answer is sent. Write-only: it is stored encrypted and read back only as a
     *        mask, and it is never echoed by a refusal
     * @param subjectUserId required when {@code subjectKind} is {@code STAFF}, and resolved inside this restaurant
     */
    public record CreateDataSubjectRequestRequest(
            @NotNull UUID clientRequestId,
            @NotNull SubjectKind subjectKind,
            @NotNull RequestKind requestKind,
            @NotNull RequestChannel channel,
            @NotNull @Size(min = 1, max = 120) String requesterName,
            @NotNull @Size(min = 3, max = 254) String requesterContact,
            UUID subjectUserId,
            @Size(max = 1000) String note) {
    }

    /**
     * @param note what was checked, in the verifier's words. Required: "verified" with no account of how is not a
     *        verification, and this is the step whose failure is itself the breach
     */
    public record VerifyRequesterIdentityRequest(
            @NotNull VerificationMethod verificationMethod,
            @NotNull @Size(min = 1, max = 1000) String note) {
    }

    /** The claims the requester identified. One unknown id fails the whole call, so a partial link cannot exist. */
    public record LinkRequestClaimsRequest(
            @NotNull @Size(min = 1, max = 50) List<@NotNull UUID> claimIds) {
    }

    /**
     * What was done to answer the request. The action decides which of the optional fields are required, which
     * {@link DataSubjectRequestService} checks because only it knows what the request is linked to.
     *
     * @param correctedValue the corrected name or identification number. Write-only, sealed beside the claim, and
     *        the previous value is never stored in clear
     */
    public record FulfilDataSubjectRequestRequest(
            @NotNull UUID clientRequestId,
            @NotNull FulfilmentAction action,
            UUID claimId,
            @Size(min = 1, max = 120) String correctedValue,
            @Size(max = 1000) String note) {
    }

    /** Close a request without fulfilling it. A withdrawal needs no reason code: withdrawal is the reason. */
    public record CloseDataSubjectRequestRequest(
            @NotNull ClosureOutcome outcome,
            ReasonCode reasonCode,
            @Size(max = 1000) String note) {
    }
}
