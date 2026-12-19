package ph.quickdish.api.privacy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditQueryService;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.discount.ClaimEvidenceCustody;
import ph.quickdish.api.discount.ClaimEvidenceCustody.ClaimRecord;
import ph.quickdish.api.discount.ClaimEvidenceCustody.ConsentRecord;
import ph.quickdish.api.discount.ClaimEvidenceCustody.OpenedClaim;
import ph.quickdish.api.discount.ClaimEvidenceState;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.identity.StaffRecordCustody;
import ph.quickdish.api.identity.StaffRecordCustody.RoleChange;
import ph.quickdish.api.identity.StaffRecordCustody.StaffRecord;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.ClosureOutcome;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.FulfilmentAction;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.ReasonCode;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.SubjectKind;
import ph.quickdish.api.privacy.PrivacyRequests.CloseDataSubjectRequestRequest;
import ph.quickdish.api.privacy.PrivacyRequests.CreateDataSubjectRequestRequest;
import ph.quickdish.api.privacy.PrivacyRequests.FulfilDataSubjectRequestRequest;
import ph.quickdish.api.privacy.PrivacyRequests.LinkRequestClaimsRequest;
import ph.quickdish.api.privacy.PrivacyRequests.VerifyRequesterIdentityRequest;
import ph.quickdish.api.privacy.PrivacyViews.ClaimConsentView;
import ph.quickdish.api.privacy.PrivacyViews.ClaimSearchPageView;
import ph.quickdish.api.privacy.PrivacyViews.ClaimSearchResultView;
import ph.quickdish.api.privacy.PrivacyViews.DataSubjectRequestDetailView;
import ph.quickdish.api.privacy.PrivacyViews.DataSubjectRequestPageView;
import ph.quickdish.api.privacy.PrivacyViews.DataSubjectRequestView;
import ph.quickdish.api.privacy.PrivacyViews.DsrLinkedClaimView;
import ph.quickdish.api.privacy.PrivacyViews.SubjectAccessPackClaimView;
import ph.quickdish.api.privacy.PrivacyViews.SubjectAccessPackRoleChangeView;
import ph.quickdish.api.privacy.PrivacyViews.SubjectAccessPackStaffAuditSummaryView;
import ph.quickdish.api.privacy.PrivacyViews.SubjectAccessPackStaffView;
import ph.quickdish.api.privacy.PrivacyViews.SubjectAccessPackView;
import ph.quickdish.api.tenant.PrivacyPolicyStore;
import ph.quickdish.api.tenant.PrivacyPolicyStore.RetentionPolicy;

/**
 * The data-subject request register: receive a request, verify who is asking, and fulfil or refuse it.
 *
 * <p>A request is always created by staff on behalf of the requester. A diner has no identity in QuickDish by
 * design — anonymous ordering, no account, no address on file — so a self-service portal would have to invent an
 * account system to protect data an anonymous product deliberately does not link to a person. Identity is verified
 * the way the card was verified in the first place: a person at the counter with it in their hand.
 *
 * <p>Nothing here fulfils automatically. An administrator names the action and the register records which one
 * closed the request, because a privacy right answered by a machine is a right nobody can show was answered.
 */
@Service
public class DataSubjectRequestService {

    private static final Logger LOG = LoggerFactory.getLogger(DataSubjectRequestService.class);

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    /** The longest window the claim search spans, which is the reports' own cap. */
    private static final int MAX_SEARCH_DAYS = 366;

    private static final String CURRENCY = "PHP";
    private static final String NOT_FOUND_DETAIL = "The requested resource was not found.";
    private static final String STATE_INVALID = "dsr-state-invalid";
    private static final String IDENTITY_UNVERIFIED = "dsr-identity-unverified";
    private static final String NOT_PURGEABLE = "dsr-not-purgeable";

    private final DataSubjectRequestStore requests;
    private final ClaimEvidenceCustody claims;
    private final StaffRecordCustody staff;
    private final PrivacyPolicyStore policies;
    private final RequesterContactCipher contacts;
    private final AuditQueryService auditQuery;
    private final AuditTrail audit;
    private final Clock clock;

    DataSubjectRequestService(DataSubjectRequestStore requests, ClaimEvidenceCustody claims,
            StaffRecordCustody staff, PrivacyPolicyStore policies, RequesterContactCipher contacts,
            AuditQueryService auditQuery, AuditTrail audit, Clock clock) {
        this.requests = requests;
        this.claims = claims;
        this.staff = staff;
        this.policies = policies;
        this.contacts = contacts;
        this.auditQuery = auditQuery;
        this.audit = audit;
        this.clock = clock;
    }

    // ----------------------------------------------------------------------------------------- the queue

    /** One page of this restaurant's own register, overdue first and then by due date. */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @Transactional(readOnly = true)
    public DataSubjectRequestPageView list(DataSubjectRequestState state, SubjectKind subjectKind, Integer page,
            Integer size) {
        TenantId tenant = TenantContext.requireTenantId();
        int pageNumber = page == null ? 0 : page;
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : size;
        if (pageNumber < 0 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw invalid("page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        Instant now = clock.instant();
        long total = requests.count(tenant, state, subjectKind);
        List<DataSubjectRequestView> items = requests
                .page(tenant, state, subjectKind, now, pageSize, (long) pageNumber * pageSize).stream()
                .map(row -> summary(row, now))
                .toList();
        int totalPages = (int) ((total + pageSize - 1) / pageSize);
        return new DataSubjectRequestPageView(items, pageNumber, pageSize, total, totalPages);
    }

    /** One request with its verification, its closure and the claims it is about. */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @Transactional(readOnly = true)
    public DataSubjectRequestDetailView get(UUID requestId) {
        TenantId tenant = TenantContext.requireTenantId();
        return detail(tenant, require(tenant, requestId));
    }

    // -------------------------------------------------------------------------------------------- intake

    /**
     * Records a request the restaurant received. The state, the due date, the receiving member and the contact's
     * mask are all the server's; none of them can be named by the body.
     *
     * @throws ApiProblemException 400 for a contact that is neither an email address nor a phone number, or a
     *         staff request that names no member; 404 when the named member is not on this team
     */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @Transactional
    public Received create(CreateDataSubjectRequestRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        CurrentStaff actor = CurrentStaff.current();
        Optional<DataSubjectRequestStore.Row> replayed = requests
                .findByClientRequestId(tenant, request.clientRequestId());
        if (replayed.isPresent()) {
            return new Received(summary(replayed.get(), clock.instant()), false);
        }

        UUID subjectUserId = requireSubject(tenant, request);
        RequesterContact.Normalized contact = contact(request.requesterContact());
        String requesterName = printable(request.requesterName(), "requesterName", 120);
        String note = printable(request.note(), "note", DataSubjectRequestStore.NOTE_MAX);
        Instant now = clock.instant();
        Instant dueAt = now.plus(Duration.ofDays(PrivacyRequests.SERVICE_LEVEL_DAYS));
        UUID id = UUID.randomUUID();
        requests.insert(tenant, id, request.clientRequestId(), request.subjectKind(), request.requestKind(),
                request.channel(), requesterName, contact.masked(),
                contacts.seal(tenant, id, contact.value()), subjectUserId, actor.userId(), now, dueAt, note);
        audit.record(AuditEvent.DSR_RECEIVED, id, null,
                AuditDetails.of(AuditEvent.DSR_RECEIVED)
                        .text("subjectKind", request.subjectKind().name())
                        .text("requestKind", request.requestKind().name())
                        .text("channel", request.channel().name())
                        .text("dueAt", dueAt.toString())
                        .build());
        LOG.info("A data-subject request was received subjectKind={} requestKind={} channel={}",
                request.subjectKind(), request.requestKind(), request.channel());
        return new Received(summary(require(tenant, id), now), true);
    }

    /** A recorded request, and whether this call is the one that recorded it. */
    public record Received(DataSubjectRequestView request, boolean created) {
    }

    // -------------------------------------------------------------------------------------- verification

    /**
     * Records that the requester's identity was checked. There is no unverify: a request answered to the wrong
     * person is a breach to be handled, not a row to be tidied.
     *
     * @throws ApiProblemException 409 {@code dsr-state-invalid} in any state but {@code RECEIVED}
     */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @Transactional
    public DataSubjectRequestView verifyIdentity(UUID requestId, VerifyRequesterIdentityRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        CurrentStaff actor = CurrentStaff.current();
        DataSubjectRequestStore.Row row = require(tenant, requestId);
        if (row.state() != DataSubjectRequestState.RECEIVED) {
            throw stateInvalid(row.state());
        }
        String note = DataSubjectRequestStore.mergeNote(row.note(),
                printable(request.note(), "note", DataSubjectRequestStore.NOTE_MAX));
        if (!requests.verify(tenant, requestId, request.verificationMethod(), actor.userId(), clock.instant(),
                note)) {
            throw stateInvalid(require(tenant, requestId).state());
        }
        LOG.info("A data-subject requester's identity was verified method={}", request.verificationMethod());
        return summary(require(tenant, requestId), clock.instant());
    }

    // --------------------------------------------------------------------------------------------- links

    /**
     * Binds the request to the claims the requester identified. Every id is resolved inside this restaurant
     * before anything is written, so a single unknown id fails the whole call and a partial link can never exist.
     *
     * @throws ApiProblemException 404 when an id is not a claim of this restaurant; 409 for a staff request or a
     *         closed one
     */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @Transactional
    public DataSubjectRequestDetailView linkClaims(UUID requestId, LinkRequestClaimsRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        CurrentStaff actor = CurrentStaff.current();
        DataSubjectRequestStore.Row row = require(tenant, requestId);
        if (row.state().isTerminal()) {
            throw stateInvalid(row.state());
        }
        if (row.subjectKind() != SubjectKind.DINER) {
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "Only a request about a diner can be linked to statutory claims.", STATE_INVALID);
        }
        List<UUID> claimIds = List.copyOf(request.claimIds());
        if (claims.claimsByIds(tenant, claimIds).size() != claimIds.size()) {
            LOG.info("Claim link refused: an id is not a claim of this restaurant");
            throw notFound();
        }
        requests.linkClaims(tenant, requestId, claimIds, actor.userId(), clock.instant());
        return detail(tenant, require(tenant, requestId));
    }

    // ---------------------------------------------------------------------------------------- fulfilment

    /**
     * Fulfils a verified request by the action the administrator names.
     *
     * @throws ApiProblemException 409 {@code dsr-identity-unverified} before the identity check, which is logged
     *         because it is the attempt this control exists to stop; 409 {@code dsr-not-purgeable} when a linked
     *         claim is still inside the statutory retention period, naming the earliest date it goes automatically;
     *         400 when the action's own fields are missing
     */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @Transactional
    public DataSubjectRequestDetailView fulfil(UUID requestId, FulfilDataSubjectRequestRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        CurrentStaff actor = CurrentStaff.current();
        DataSubjectRequestStore.Row row = require(tenant, requestId);
        requireVerified(row);
        FulfilmentAction action = request.action();
        if (action.isDiner() != (row.subjectKind() == SubjectKind.DINER)) {
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "That action does not apply to this kind of request.", STATE_INVALID);
        }

        Instant now = clock.instant();
        List<UUID> linked = requests.linkedClaimIds(tenant, requestId);
        int affected = switch (action) {
            case DINER_ACCESS_PACK, STAFF_ACCESS_PACK -> linked.size();
            case DINER_NAME_CORRECTION -> {
                claims.rewriteName(tenant, requireLinkedClaim(request, linked), requestId,
                        requireCorrectedValue(request), actor.userId(), now);
                yield 1;
            }
            case DINER_ID_REFERENCE_ANNOTATION -> {
                claims.annotateIdReference(tenant, requireLinkedClaim(request, linked), requestId,
                        requireCorrectedValue(request), actor.userId(), now);
                yield 1;
            }
            case DINER_EVIDENCE_PURGE -> {
                requirePurgeable(tenant, linked, now);
                yield claims.purgeOnRequest(tenant, linked, requestId, now).size();
            }
            case STAFF_ERASURE -> {
                staff.erase(tenant, row.subjectUserId());
                yield 1;
            }
        };

        String note = DataSubjectRequestStore.mergeNote(row.note(),
                printable(request.note(), "note", DataSubjectRequestStore.NOTE_MAX));
        if (!requests.fulfil(tenant, requestId, action, actor.userId(), now, note)) {
            throw stateInvalid(require(tenant, requestId).state());
        }
        recordFulfilment(row, action, affected, now, requestId);
        LOG.info("A data-subject request was fulfilled action={} affectedRecords={}", action, affected);
        return detail(tenant, require(tenant, requestId));
    }

    /**
     * Closes a request without fulfilling it. A withdrawal is stored as {@code WITHDRAWN} and audited as
     * {@code DSR_REFUSED} with {@code WITHDRAWN_BY_REQUESTER}: the audit catalog is frozen and already carries
     * "closed without fulfilling", and the register labels the row so the console never shows the compromise.
     *
     * @throws ApiProblemException 400 when a refusal names no reason; 409 {@code dsr-state-invalid} for a request
     *         that is already closed, because there is no reopen
     */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @Transactional
    public DataSubjectRequestView close(UUID requestId, CloseDataSubjectRequestRequest request) {
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        CurrentStaff actor = CurrentStaff.current();
        DataSubjectRequestStore.Row row = require(tenant, requestId);
        if (row.state().isTerminal()) {
            throw stateInvalid(row.state());
        }
        boolean withdrawn = request.outcome() == ClosureOutcome.WITHDRAWN;
        ReasonCode reasonCode = withdrawn ? ReasonCode.WITHDRAWN_BY_REQUESTER : request.reasonCode();
        if (reasonCode == null) {
            throw invalid("reasonCode is required when a request is refused.");
        }
        if (!withdrawn && reasonCode == ReasonCode.WITHDRAWN_BY_REQUESTER) {
            throw invalid("WITHDRAWN_BY_REQUESTER is the reason of a withdrawal, not of a refusal.");
        }
        Instant now = clock.instant();
        Instant eligibleAt = reasonCode == ReasonCode.STATUTORY_RETENTION
                ? earliestEligibleAt(tenant, requests.linkedClaimIds(tenant, requestId))
                : null;
        DataSubjectRequestState target = withdrawn
                ? DataSubjectRequestState.WITHDRAWN : DataSubjectRequestState.REFUSED;
        String note = DataSubjectRequestStore.mergeNote(row.note(),
                printable(request.note(), "note", DataSubjectRequestStore.NOTE_MAX));
        if (!requests.close(tenant, requestId, target, reasonCode, eligibleAt, actor.userId(), now, note)) {
            throw stateInvalid(require(tenant, requestId).state());
        }
        audit.record(AuditEvent.DSR_REFUSED, requestId, null,
                AuditDetails.of(AuditEvent.DSR_REFUSED)
                        .text("requestKind", row.requestKind().name())
                        .text("reasonCode", reasonCode.name())
                        .text("eligibleAt", eligibleAt == null ? null : eligibleAt.toString())
                        .build());
        LOG.info("A data-subject request was closed without fulfilment outcome={} reasonCode={}",
                target, reasonCode);
        return summary(require(tenant, requestId), now);
    }

    // --------------------------------------------------------------------------------------- access pack

    /**
     * Everything this product holds about the data subject of one verified request, for the restaurant to print
     * and hand over.
     *
     * <p>It is the only read in the product that returns a decrypted claimant name and a full identification
     * number, so it requires {@code CLAIM_EVIDENCE_READ} beside {@code DSR_HANDLE} — both of which an administrator
     * holds, which is why no new permission exists — and every read of it is recorded in the trail.
     *
     * @throws ApiProblemException 409 {@code dsr-identity-unverified} for a request whose requester has not been
     *         verified; 403 without {@code CLAIM_EVIDENCE_READ}
     */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE') and hasAuthority('PERM_CLAIM_EVIDENCE_READ')")
    @Transactional
    public SubjectAccessPackView accessPack(UUID requestId) {
        TenantId tenant = TenantContext.requireTenantId();
        DataSubjectRequestStore.Row row = require(tenant, requestId);
        if (row.state() == DataSubjectRequestState.RECEIVED) {
            LOG.warn("An access pack was requested before the requester's identity was verified requestId={}",
                    requestId);
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "Verify the requester's identity before producing an access pack.", IDENTITY_UNVERIFIED);
        }
        Instant now = clock.instant();
        RetentionPolicy policy = policy(tenant);
        List<SubjectAccessPackClaimView> packClaims = new ArrayList<>();
        if (row.subjectKind() == SubjectKind.DINER) {
            for (OpenedClaim opened : claims.openForAccessPack(tenant, requests.linkedClaimIds(tenant, requestId))) {
                packClaims.add(packClaim(tenant, opened));
            }
            // One row for the pack, with no subject: the act is "this person unsealed the names these claims
            // hold", and the pack may cover several claims of one person.
            audit.record(AuditEvent.CLAIM_EVIDENCE_VIEWED, null, null, AuditDetails.NONE);
        }
        SubjectAccessPackStaffView staffView = row.subjectKind() == SubjectKind.STAFF
                ? staffPack(tenant, row, requestId) : null;
        return new SubjectAccessPackView(requestId, row.subjectKind(), row.requesterName(), now,
                policy.claimEvidenceDays(), packClaims, staffView);
    }

    // ------------------------------------------------------------------------------------- claim search

    /**
     * The claims a staff member searches with the requester in front of them, so the right ones can be linked.
     * Results carry the mask and never a name: identifying the right records is done from the card in the person's
     * hand, not by reading the evidence on file.
     *
     * @throws ApiProblemException 400 for a missing or inverted range, or one longer than 366 days
     */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @Transactional(readOnly = true)
    public ClaimSearchPageView searchClaims(LocalDate from, LocalDate to, StatutoryClaimType claimType,
            String maskedReference, Integer page, Integer size) {
        TenantId tenant = TenantContext.requireTenantId();
        if (from == null || to == null) {
            throw invalid("from and to are required restaurant-local dates.");
        }
        if (to.isBefore(from) || from.plusDays(MAX_SEARCH_DAYS).isBefore(to)) {
            throw invalid("The range must start on or before it ends and span at most 366 days.");
        }
        int pageNumber = page == null ? 0 : page;
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : size;
        if (pageNumber < 0 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw invalid("page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        String mask = maskedReference == null || maskedReference.isBlank() ? null : maskedReference.strip();
        if (mask != null && mask.length() > 32) {
            throw invalid("maskedReference must be at most 32 characters.");
        }
        long total = claims.searchCount(tenant, from, to, claimType, mask);
        List<ClaimSearchResultView> items = claims
                .search(tenant, from, to, claimType, mask, pageSize, (long) pageNumber * pageSize).stream()
                .map(claim -> new ClaimSearchResultView(claim.claimId(), claim.type(), claim.status(),
                        claim.idType(), claim.idReferenceMasked(), claim.submittedAt(), evidenceState(claim),
                        claim.orderNumber(), claim.shareDocumentNumber()))
                .toList();
        int totalPages = (int) ((total + pageSize - 1) / pageSize);
        return new ClaimSearchPageView(items, pageNumber, pageSize, total, totalPages);
    }

    // -------------------------------------------------------------------------------------------- shared

    private DataSubjectRequestStore.Row require(TenantId tenant, UUID requestId) {
        return requests.find(tenant, requestId).orElseThrow(DataSubjectRequestService::notFound);
    }

    /** A staff request names the member it is about, and that member has to be on this team. */
    private UUID requireSubject(TenantId tenant, CreateDataSubjectRequestRequest request) {
        if (request.subjectKind() != SubjectKind.STAFF) {
            return null;
        }
        if (request.subjectUserId() == null) {
            throw invalid("subjectUserId is required for a request about a staff member.");
        }
        return staff.findMember(tenant, request.subjectUserId())
                .map(StaffRecord::staffId)
                .orElseThrow(DataSubjectRequestService::notFound);
    }

    private static void requireVerified(DataSubjectRequestStore.Row row) {
        if (row.state() == DataSubjectRequestState.IDENTITY_VERIFIED) {
            return;
        }
        if (row.state() == DataSubjectRequestState.RECEIVED) {
            LOG.warn("A fulfilment was attempted before the requester's identity was verified requestId={}",
                    row.id());
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "Verify the requester's identity before fulfilling this request.", IDENTITY_UNVERIFIED);
        }
        throw stateInvalid(row.state());
    }

    /**
     * Refuses the whole purge unless every linked claim is already outside its statutory period, naming the
     * earliest date the evidence goes automatically. A refusal that does not say when is indistinguishable from no.
     */
    private void requirePurgeable(TenantId tenant, List<UUID> linked, Instant now) {
        if (linked.isEmpty()) {
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "Link the claims this request is about before purging their evidence.", STATE_INVALID);
        }
        int retentionDays = policy(tenant).claimEvidenceDays();
        Instant earliest = null;
        boolean undated = false;
        for (ClaimRecord claim : claims.claimsByIds(tenant, linked)) {
            if (!claim.evidenceHeld()) {
                continue;
            }
            Instant eligibleAt = PrivacyPolicy.eligibleAt(claim.submittedAt(), claim.status(), retentionDays);
            if (eligibleAt == null) {
                // A claim still waiting for a decision has no period yet, so there is no date to promise.
                undated = true;
            } else if (eligibleAt.isAfter(now)) {
                earliest = earliest == null || eligibleAt.isBefore(earliest) ? eligibleAt : earliest;
            }
        }
        if (undated) {
            LOG.info("A deletion request was refused: a linked claim has not been decided yet");
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "One of these claims is still waiting for a decision. Decide it first.", NOT_PURGEABLE);
        }
        if (earliest != null) {
            LOG.info("A deletion request was refused: a linked claim is still inside the retention period");
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    ("Tax law still requires these records. The name and identification number are destroyed "
                            + "automatically on %s.").formatted(earliest), NOT_PURGEABLE);
        }
    }

    /** The earliest date any linked claim's evidence goes automatically, which a lawful refusal names. */
    private Instant earliestEligibleAt(TenantId tenant, List<UUID> linked) {
        int retentionDays = policy(tenant).claimEvidenceDays();
        Instant earliest = null;
        for (ClaimRecord claim : claims.claimsByIds(tenant, linked)) {
            Instant eligibleAt = PrivacyPolicy.eligibleAt(claim.submittedAt(), claim.status(), retentionDays);
            if (eligibleAt != null && (earliest == null || eligibleAt.isBefore(earliest))) {
                earliest = eligibleAt;
            }
        }
        return earliest;
    }

    private UUID requireLinkedClaim(FulfilDataSubjectRequestRequest request, List<UUID> linked) {
        if (request.claimId() == null) {
            throw invalid("claimId is required for a correction or an annotation.");
        }
        if (!linked.contains(request.claimId())) {
            throw invalid("claimId must be a claim this request is linked to.");
        }
        return request.claimId();
    }

    private static String requireCorrectedValue(FulfilDataSubjectRequestRequest request) {
        String value = request.correctedValue() == null ? null : request.correctedValue().strip();
        if (value == null || value.isEmpty()) {
            throw invalid("correctedValue is required for a correction or an annotation.");
        }
        if (value.chars().anyMatch(Character::isISOControl)) {
            throw invalid("correctedValue must not contain control characters.");
        }
        return value;
    }

    private void recordFulfilment(DataSubjectRequestStore.Row row, FulfilmentAction action, int affected,
            Instant now, UUID requestId) {
        audit.record(AuditEvent.DSR_FULFILLED, requestId, null,
                AuditDetails.of(AuditEvent.DSR_FULFILLED)
                        .text("requestKind", row.requestKind().name())
                        .text("verificationMethod",
                                row.verificationMethod() == null ? null : row.verificationMethod().name())
                        .number("linkedRecordCount", affected)
                        .number("daysToClose", Duration.between(row.receivedAt(), now).toDays())
                        .build());
        // STAFF_ACCESS_PACK writes no export row here: the export happens when the pack is actually read, and
        // recording it twice would make the trail claim two disclosures where there was one.
        if (action == FulfilmentAction.STAFF_ERASURE) {
            audit.record(AuditEvent.STAFF_DATA_ERASED, row.subjectUserId(), null,
                    AuditDetails.of(AuditEvent.STAFF_DATA_ERASED)
                            .id("requestId", requestId)
                            .build());
        }
    }

    private SubjectAccessPackStaffView staffPack(TenantId tenant, DataSubjectRequestStore.Row row,
            UUID requestId) {
        StaffRecord member = staff.findMember(tenant, row.subjectUserId())
                .orElseThrow(DataSubjectRequestService::notFound);
        List<SubjectAccessPackRoleChangeView> history = staff.roleHistory(tenant, row.subjectUserId()).stream()
                .map(DataSubjectRequestService::roleChange)
                .toList();
        List<SubjectAccessPackStaffAuditSummaryView> summary = auditQuery
                .actorActivity(tenant, row.subjectUserId()).stream()
                .map(activity -> new SubjectAccessPackStaffAuditSummaryView(activity.category(),
                        activity.rowCount(), activity.earliestAt(), activity.latestAt()))
                .toList();
        audit.record(AuditEvent.STAFF_DATA_EXPORTED, row.subjectUserId(), member.displayName(),
                AuditDetails.of(AuditEvent.STAFF_DATA_EXPORTED)
                        .id("requestId", requestId)
                        .number("changeEventCount", history.size())
                        .build());
        return new SubjectAccessPackStaffView(member.staffId(), member.displayName(), member.email(),
                member.status(), member.roles(), member.createdAt(), member.deactivatedAt(), history, summary);
    }

    private static SubjectAccessPackRoleChangeView roleChange(RoleChange change) {
        return new SubjectAccessPackRoleChangeView(change.action().name(), change.previousRoles(),
                change.newRoles(), change.changedAt());
    }

    private SubjectAccessPackClaimView packClaim(TenantId tenant, OpenedClaim opened) {
        ClaimRecord claim = opened.claim();
        ClaimConsentView consent = claims.consentOf(tenant, claim.claimId())
                .map(DataSubjectRequestService::consentView)
                .orElse(null);
        return new SubjectAccessPackClaimView(claim.claimId(), claim.type(), claim.status(), claim.idType(),
                claim.idReferenceMasked(), opened.customerName(), opened.idReference(), evidenceState(claim),
                claim.evidencePurgedAt(), claim.submittedAt(), claim.decidedAt(), claim.decidedBy(),
                claim.rejectionReason(), consent, opened.discountCentavos(), opened.payableCentavos(), CURRENCY);
    }

    private static ClaimConsentView consentView(ConsentRecord consent) {
        return new ClaimConsentView(consent.noticeVersion(), consent.acknowledged(), consent.channel().name(),
                consent.givenAt(), consent.recordedBy(), consent.withdrawnAt());
    }

    private DataSubjectRequestView summary(DataSubjectRequestStore.Row row, Instant now) {
        return new DataSubjectRequestView(row.id(), row.subjectKind(), row.requestKind(), row.channel(),
                row.state(), row.requesterName(), row.requesterContactMasked(), row.contactPurgedAt(),
                row.subjectUserId(), row.receivedBy(), row.receivedAt(), row.dueAt(), row.closedAt(),
                row.reasonCode(), row.eligibleAt(), overdue(row, now));
    }

    private DataSubjectRequestDetailView detail(TenantId tenant, DataSubjectRequestStore.Row row) {
        Instant now = clock.instant();
        int retentionDays = policy(tenant).claimEvidenceDays();
        List<DsrLinkedClaimView> linked = claims
                .claimsByIds(tenant, requests.linkedClaimIds(tenant, row.id())).stream()
                .map(claim -> new DsrLinkedClaimView(claim.claimId(), claim.type(), claim.status(),
                        claim.idType(), claim.idReferenceMasked(), claim.submittedAt(), claim.decidedAt(),
                        evidenceState(claim), claim.evidencePurgedAt(),
                        claim.evidenceHeld()
                                ? PrivacyPolicy.eligibleAt(claim.submittedAt(), claim.status(), retentionDays)
                                : null))
                .toList();
        return new DataSubjectRequestDetailView(row.id(), row.subjectKind(), row.requestKind(), row.channel(),
                row.state(), row.requesterName(), row.requesterContactMasked(), row.contactPurgedAt(),
                row.subjectUserId(), row.receivedBy(), row.receivedAt(), row.dueAt(), row.closedAt(),
                row.reasonCode(), row.eligibleAt(), overdue(row, now), row.verificationMethod(), row.verifiedBy(),
                row.verifiedAt(), row.closedBy(), row.note(), row.fulfilmentAction(), linked);
    }

    private static boolean overdue(DataSubjectRequestStore.Row row, Instant now) {
        return row.closedAt() == null && row.dueAt().isBefore(now);
    }

    private static ClaimEvidenceState evidenceState(ClaimRecord claim) {
        return claim.evidenceHeld() ? ClaimEvidenceState.AVAILABLE : ClaimEvidenceState.PURGED;
    }

    private RetentionPolicy policy(TenantId tenant) {
        return policies.policyFor(tenant).orElseThrow(DataSubjectRequestService::notFound);
    }

    private static RequesterContact.Normalized contact(String raw) {
        try {
            return RequesterContact.of(raw);
        } catch (IllegalArgumentException e) {
            // Never the value: a refusal about a contact must not echo the contact.
            throw invalid(e.getMessage());
        }
    }

    private static String printable(String value, String field, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > max || trimmed.chars().anyMatch(Character::isISOControl)) {
            throw invalid("%s must be at most %d characters without control characters.".formatted(field, max));
        }
        return trimmed;
    }

    private static ApiProblemException stateInvalid(DataSubjectRequestState state) {
        LOG.info("A data-subject request transition was refused state={}", state);
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This request is %s and cannot change that way.".formatted(state.name()), STATE_INVALID);
    }

    private static ApiProblemException invalid(String detail) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, detail);
    }

    private static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
    }
}
