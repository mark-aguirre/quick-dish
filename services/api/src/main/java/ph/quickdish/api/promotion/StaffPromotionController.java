package ph.quickdish.api.promotion;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionRequests.CreatePromotionRequest;
import ph.quickdish.api.promotion.PromotionRequests.PromotionVersionRequest;
import ph.quickdish.api.promotion.PromotionRequests.UpdatePromotionRequest;
import ph.quickdish.api.promotion.PromotionViews.PromotionAnalyticsView;
import ph.quickdish.api.promotion.PromotionViews.PromotionPage;
import ph.quickdish.api.promotion.PromotionViews.PromotionStatus;
import ph.quickdish.api.promotion.PromotionViews.PromotionView;

/** HTTP transport for ADMIN promotion lifecycle management. */
@RestController
@RequestMapping("/api/staff/v1/promotions")
class StaffPromotionController {

    private static final String PROMOTIONS = "/api/staff/v1/promotions/";

    private final PromotionService promotions;
    private final PromotionAnalyticsService analytics;

    StaffPromotionController(PromotionService promotions, PromotionAnalyticsService analytics) {
        this.promotions = promotions;
        this.analytics = analytics;
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_READ')")
    @GetMapping
    PromotionPage list(
            @RequestParam(required = false) PromotionStatus status,
            @RequestParam(required = false) PromotionType type,
            @RequestParam(required = false) ActivationMode activation,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int size) {
        return promotions.list(status, type, activation, page, size);
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @PostMapping
    ResponseEntity<PromotionView> create(@Valid @RequestBody CreatePromotionRequest request) {
        PromotionView created = promotions.create(request);
        return ResponseEntity.created(URI.create(PROMOTIONS + created.id()))
                .cacheControl(CacheControl.noStore()).body(created);
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_READ')")
    @GetMapping("/{promotionId}")
    ResponseEntity<PromotionView> get(@PathVariable UUID promotionId) {
        return noStore(promotions.get(promotionId));
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @PutMapping("/{promotionId}")
    ResponseEntity<PromotionView> update(@PathVariable UUID promotionId,
            @Valid @RequestBody UpdatePromotionRequest request) {
        return noStore(promotions.update(promotionId, request));
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @PostMapping("/{promotionId}/publish")
    ResponseEntity<PromotionView> publish(@PathVariable UUID promotionId,
            @Valid @RequestBody PromotionVersionRequest request) {
        return noStore(promotions.publish(promotionId, request.expectedVersion()));
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @PostMapping("/{promotionId}/pause")
    ResponseEntity<PromotionView> pause(@PathVariable UUID promotionId,
            @Valid @RequestBody PromotionVersionRequest request) {
        return noStore(promotions.pause(promotionId, request.expectedVersion()));
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @PostMapping("/{promotionId}/resume")
    ResponseEntity<PromotionView> resume(@PathVariable UUID promotionId,
            @Valid @RequestBody PromotionVersionRequest request) {
        return noStore(promotions.resume(promotionId, request.expectedVersion()));
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @PostMapping("/{promotionId}/archive")
    ResponseEntity<PromotionView> archive(@PathVariable UUID promotionId,
            @Valid @RequestBody PromotionVersionRequest request) {
        return noStore(promotions.archive(promotionId, request.expectedVersion()));
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_READ')")
    @GetMapping("/{promotionId}/analytics")
    ResponseEntity<PromotionAnalyticsView> analytics(@PathVariable UUID promotionId,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(analytics.analytics(promotionId, from, to));
    }

    private static ResponseEntity<PromotionView> noStore(PromotionView view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }
}
