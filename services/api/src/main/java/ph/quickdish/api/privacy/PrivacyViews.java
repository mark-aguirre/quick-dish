package ph.quickdish.api.privacy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.audit.AuditCategory;
import ph.quickdish.api.discount.ClaimEvidenceState;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.identity.StaffMemberStatus;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.FulfilmentAction;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.ReasonCode;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.RequestChannel;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.RequestKind;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.SubjectKind;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.VerificationMethod;
import ph.quickdish.api.tenant.PrivacyPolicyStore.DpoContact;

/**
 * What the console reads back from the privacy program. Only one record here carries a decrypted claimant name and
 * a full identification number — {@link SubjectAccessPackView}, which answers a verified access request and is
 * never cached or stored — and nothing here ever carries a requester's contact in clear.
 */
public final class PrivacyViews {

    private PrivacyViews() {
    }

    /**
     * @param noticeVersion the version this build renders, which is what a diner is shown and what a consent
     *        record names
     * @param publishedVersion the version the restaurant published, or null when it has published none
     * @param dpoContactPresent false makes publication a conflict: a notice that names nobody to contact answers
     *        no data subject
     */
    public record PrivacyNoticeStateView(String noticeVersion, String publishedVersion, Instant publishedAt,
            UUID publishedBy, boolean dpoContactPresent) {
    }

    /** The notice state together with the document itself, exactly as a diner reads it. */
    public record PrivacyNoticeDocumentView(String noticeVersion, String publishedVersion, Instant publishedAt,
            UUID publishedBy, boolean dpoContactPresent, String controllerName, int retentionYears,
            DpoContact dpo, List<PrivacyNotice.Section> sections) {
        public PrivacyNoticeDocumentView {
            sections = List.copyOf(sections);
        }
    }

    /**
     * One request in the register.
     *
     * @param requesterContactMasked the contact as a mask, and null once it has been destroyed under the
     *        register's own retention period
     * @param overdue true when the request is open and its due date has passed; the queue is worked overdue first
     */
    public record DataSubjectRequestView(UUID id, SubjectKind subjectKind, RequestKind requestKind,
            RequestChannel channel, DataSubjectRequestState state, String requesterName,
            String requesterContactMasked, Instant contactPurgedAt, UUID subjectUserId, UUID receivedBy,
            Instant receivedAt, Instant dueAt, Instant closedAt, ReasonCode reasonCode, Instant eligibleAt,
            boolean overdue) {
    }

    /** The request with its verification, its closure and the claims it has been linked to. */
    public record DataSubjectRequestDetailView(UUID id, SubjectKind subjectKind, RequestKind requestKind,
            RequestChannel channel, DataSubjectRequestState state, String requesterName,
            String requesterContactMasked, Instant contactPurgedAt, UUID subjectUserId, UUID receivedBy,
            Instant receivedAt, Instant dueAt, Instant closedAt, ReasonCode reasonCode, Instant eligibleAt,
            boolean overdue, VerificationMethod verificationMethod, UUID verifiedBy, Instant verifiedAt,
            UUID closedBy, String note, FulfilmentAction fulfilmentAction, List<DsrLinkedClaimView> linkedClaims) {
        public DataSubjectRequestDetailView {
            linkedClaims = List.copyOf(linkedClaims);
        }
    }

    /**
     * One claim a request is about, by mask and decision only.
     *
     * @param evidenceEligibleAt when this claim's evidence becomes purgeable, counted from the end of the Manila
     *        year it was submitted in, and null once it has been purged. It is the date a lawful refusal names
     */
    public record DsrLinkedClaimView(UUID claimId, StatutoryClaimType type, StatutoryClaimStatus status,
            String idType, String idReferenceMasked, Instant submittedAt, Instant decidedAt,
            ClaimEvidenceState evidenceState, Instant evidencePurgedAt, Instant evidenceEligibleAt) {
    }

    public record DataSubjectRequestPageView(List<DataSubjectRequestView> items, int page, int size,
            long totalElements, int totalPages) {
        public DataSubjectRequestPageView {
            items = List.copyOf(items);
        }
    }

    /**
     * One claim as an access request is answered about it. This is the only place a stored claimant name and a full
     * identification number are ever returned.
     *
     * @param customerName null once the evidence has been purged, which {@code evidencePurgedAt} dates
     */
    public record SubjectAccessPackClaimView(UUID claimId, StatutoryClaimType type, StatutoryClaimStatus status,
            String idType, String idReferenceMasked, String customerName, String idReference,
            ClaimEvidenceState evidenceState, Instant evidencePurgedAt, Instant submittedAt, Instant decidedAt,
            UUID decidedBy, String rejectionReason, ClaimConsentView consent, long discountCentavos,
            long payableCentavos, String currency) {
    }

    /** The acknowledgement recorded with one claim. It carries no name and no contact. */
    public record ClaimConsentView(String noticeVersion, boolean acknowledged, String channel, Instant givenAt,
            UUID recordedBy, Instant withdrawnAt) {
    }

    /**
     * How many audited acts a member performed, by category and over which window. The rows themselves are not
     * listed: an audit row names other people's acts as well, and an access request is about the requester.
     */
    public record SubjectAccessPackStaffAuditSummaryView(AuditCategory category, long rowCount, Instant earliestAt,
            Instant latestAt) {
    }

    /** The staff member's own record, for a request about a member of the team. */
    public record SubjectAccessPackStaffView(UUID staffId, String displayName, String email,
            StaffMemberStatus status, List<String> roles, Instant createdAt, Instant deactivatedAt,
            List<SubjectAccessPackRoleChangeView> roleHistory,
            List<SubjectAccessPackStaffAuditSummaryView> auditSummary) {
        public SubjectAccessPackStaffView {
            roles = List.copyOf(roles);
            roleHistory = List.copyOf(roleHistory);
            auditSummary = List.copyOf(auditSummary);
        }
    }

    public record SubjectAccessPackRoleChangeView(String action, List<String> previousRoles,
            List<String> newRoles, Instant changedAt) {
    }

    /**
     * Everything QuickDish holds about one data subject, rendered for the restaurant to print and hand over,
     * because the product sends a diner nothing by design.
     */
    public record SubjectAccessPackView(UUID requestId, SubjectKind subjectKind, String requesterName,
            Instant generatedAt, int claimEvidenceRetentionDays, List<SubjectAccessPackClaimView> claims,
            SubjectAccessPackStaffView staff) {
        public SubjectAccessPackView {
            claims = List.copyOf(claims);
        }
    }

    /** One claim as the link search shows it: never a name and never a full identification number. */
    public record ClaimSearchResultView(UUID claimId, StatutoryClaimType type, StatutoryClaimStatus status,
            String idType, String idReferenceMasked, Instant submittedAt, ClaimEvidenceState evidenceState,
            String orderNumber, String shareDocumentNumber) {
    }

    public record ClaimSearchPageView(List<ClaimSearchResultView> items, int page, int size, long totalElements,
            int totalPages) {
        public ClaimSearchPageView {
            items = List.copyOf(items);
        }
    }
}
