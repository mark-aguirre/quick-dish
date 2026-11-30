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

/** ADMIN-only review endpoints for one restaurant's statutory claims. */
@RestController
@RequestMapping("/api/staff/v1/discount-claims")
@PreAuthorize("hasRole('ADMIN')")
class StaffDiscountClaimController {

    private final StaffDiscountClaimService service;

    StaffDiscountClaimController(StaffDiscountClaimService service) {
        this.service = service;
    }

    @GetMapping
    ResponseEntity<ClaimPage> list(
            @RequestParam(defaultValue = "PENDING") StatutoryClaimStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(status, page, size));
    }

    @GetMapping("/{claimId}")
    ResponseEntity<ClaimDetail> get(@PathVariable UUID claimId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(claimId));
    }

    @PostMapping("/{claimId}/verify")
    ResponseEntity<ClaimDetail> verify(@PathVariable UUID claimId, @Valid @RequestBody VerifyRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.verify(claimId, request.expectedVersion()));
    }

    @PostMapping("/{claimId}/reject")
    ResponseEntity<ClaimDetail> reject(@PathVariable UUID claimId, @Valid @RequestBody RejectRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.reject(claimId, request.expectedVersion(), request.reason()));
    }
}
