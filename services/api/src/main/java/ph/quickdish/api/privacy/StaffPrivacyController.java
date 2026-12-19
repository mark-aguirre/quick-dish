package ph.quickdish.api.privacy;

import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.SubjectKind;
import ph.quickdish.api.privacy.PrivacyRequests.CloseDataSubjectRequestRequest;
import ph.quickdish.api.privacy.PrivacyRequests.CreateDataSubjectRequestRequest;
import ph.quickdish.api.privacy.PrivacyRequests.FulfilDataSubjectRequestRequest;
import ph.quickdish.api.privacy.PrivacyRequests.LinkRequestClaimsRequest;
import ph.quickdish.api.privacy.PrivacyRequests.VerifyRequesterIdentityRequest;
import ph.quickdish.api.privacy.PrivacyViews.ClaimSearchPageView;
import ph.quickdish.api.privacy.PrivacyViews.DataSubjectRequestDetailView;
import ph.quickdish.api.privacy.PrivacyViews.DataSubjectRequestPageView;
import ph.quickdish.api.privacy.PrivacyViews.DataSubjectRequestView;
import ph.quickdish.api.privacy.PrivacyViews.PrivacyNoticeDocumentView;
import ph.quickdish.api.privacy.PrivacyViews.PrivacyNoticeStateView;
import ph.quickdish.api.privacy.PrivacyViews.SubjectAccessPackView;

/**
 * The restaurant's own privacy program: its notice, and the register of data-subject requests.
 *
 * <p>Every response is {@code no-store}. One of them carries a decrypted claimant name and a full identification
 * number, and the rest describe who asked what about their personal data; none of it belongs in a cache.
 */
@RestController
@RequestMapping("/api/staff/v1/privacy")
class StaffPrivacyController {

    private final DataSubjectRequestService requests;
    private final PrivacyNoticeService notices;

    StaffPrivacyController(DataSubjectRequestService requests, PrivacyNoticeService notices) {
        this.requests = requests;
        this.notices = notices;
    }

    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @GetMapping("/notice")
    ResponseEntity<PrivacyNoticeDocumentView> notice() {
        return noStore().body(notices.read());
    }

    @PreAuthorize("hasAuthority('PERM_PRIVACY_WRITE')")
    @PostMapping("/notice/publish")
    ResponseEntity<PrivacyNoticeStateView> publishNotice() {
        return noStore().body(notices.publish());
    }

    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @GetMapping("/requests")
    ResponseEntity<DataSubjectRequestPageView> list(
            @RequestParam(required = false) DataSubjectRequestState state,
            @RequestParam(required = false) SubjectKind subjectKind,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return noStore().body(requests.list(state, subjectKind, page, size));
    }

    /** A replayed request key answers {@code 200} with the request it already created; a new one answers 201. */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @PostMapping("/requests")
    ResponseEntity<DataSubjectRequestView> create(
            @Valid @RequestBody CreateDataSubjectRequestRequest request) {
        DataSubjectRequestService.Received received = requests.create(request);
        return ResponseEntity.status(received.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(received.request());
    }

    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @GetMapping("/requests/{requestId}")
    ResponseEntity<DataSubjectRequestDetailView> get(@PathVariable UUID requestId) {
        return noStore().body(requests.get(requestId));
    }

    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @PostMapping("/requests/{requestId}/identity")
    ResponseEntity<DataSubjectRequestView> verifyIdentity(@PathVariable UUID requestId,
            @Valid @RequestBody VerifyRequesterIdentityRequest request) {
        return noStore().body(requests.verifyIdentity(requestId, request));
    }

    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @PostMapping("/requests/{requestId}/claims")
    ResponseEntity<DataSubjectRequestDetailView> linkClaims(@PathVariable UUID requestId,
            @Valid @RequestBody LinkRequestClaimsRequest request) {
        return noStore().body(requests.linkClaims(requestId, request));
    }

    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @PostMapping("/requests/{requestId}/fulfilment")
    ResponseEntity<DataSubjectRequestDetailView> fulfil(@PathVariable UUID requestId,
            @Valid @RequestBody FulfilDataSubjectRequestRequest request) {
        return noStore().body(requests.fulfil(requestId, request));
    }

    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @PostMapping("/requests/{requestId}/closure")
    ResponseEntity<DataSubjectRequestView> close(@PathVariable UUID requestId,
            @Valid @RequestBody CloseDataSubjectRequestRequest request) {
        return noStore().body(requests.close(requestId, request));
    }

    /** The one response in the product that carries a decrypted name, so it also needs evidence-read. */
    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE') and hasAuthority('PERM_CLAIM_EVIDENCE_READ')")
    @GetMapping("/requests/{requestId}/access-pack")
    ResponseEntity<SubjectAccessPackView> accessPack(@PathVariable UUID requestId) {
        return noStore().body(requests.accessPack(requestId));
    }

    @PreAuthorize("hasAuthority('PERM_DSR_HANDLE')")
    @GetMapping("/claim-search")
    ResponseEntity<ClaimSearchPageView> searchClaims(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) StatutoryClaimType claimType,
            @RequestParam(required = false) String maskedReference,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return noStore().body(requests.searchClaims(from, to, claimType, maskedReference, page, size));
    }

    private static ResponseEntity.BodyBuilder noStore() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore());
    }
}
