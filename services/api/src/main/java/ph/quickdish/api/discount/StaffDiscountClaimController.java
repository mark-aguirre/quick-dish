package ph.quickdish.api.discount;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.discount.DiscountClaimRequests.RejectRequest;
import ph.quickdish.api.discount.DiscountClaimRequests.VerifyRequest;
import ph.quickdish.api.discount.DiscountClaimViews.ClaimDetail;
import ph.quickdish.api.discount.DiscountClaimViews.ClaimPage;

/**
 * Review endpoints for one restaurant's statutory claims. Reading the queue and deciding a claim are counter work,
 * because the cashier is the person who inspects the identification; the name on it is masked unless the caller
 * also holds {@code CLAIM_EVIDENCE_READ}.
 */
@RestController
@RequestMapping("/api/staff/v1/discount-claims")
class StaffDiscountClaimController {

    private final StaffDiscountClaimService service;

    StaffDiscountClaimController(StaffDiscountClaimService service) {
        this.service = service;
    }

    @PreAuthorize("hasAuthority('PERM_DISCOUNT_CLAIM_READ')")
    @GetMapping
    ResponseEntity<ClaimPage> list(
            @RequestParam(defaultValue = "PENDING") StatutoryClaimStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(status, page, size));
    }

    @PreAuthorize("hasAuthority('PERM_DISCOUNT_CLAIM_READ')")
    @GetMapping("/{claimId}")
    ResponseEntity<ClaimDetail> get(@PathVariable UUID claimId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(claimId));
    }

    @PreAuthorize("hasAuthority('PERM_DISCOUNT_CLAIM_DECIDE')")
    @PostMapping("/{claimId}/verify")
    ResponseEntity<ClaimDetail> verify(@PathVariable UUID claimId, @Valid @RequestBody VerifyRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.verify(claimId, request.expectedVersion()));
    }

    @PreAuthorize("hasAuthority('PERM_DISCOUNT_CLAIM_DECIDE')")
    @PostMapping("/{claimId}/reject")
    ResponseEntity<ClaimDetail> reject(@PathVariable UUID claimId, @Valid @RequestBody RejectRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.reject(claimId, request.expectedVersion(), request.reason()));
    }
}
