package ph.quickdish.api.audit;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.audit.AuditViews.AuditEventPageView;

/**
 * The restaurant's own audit trail, for the roles that hold {@code AUDIT_READ}: the owner and the shift lead. A
 * counter or kitchen token gets {@code 403}.
 *
 * <p>Transport only: the restaurant comes from the access token, never from a parameter, and both dates are
 * required so an unbounded read of the whole trail cannot be asked for by omission. Nothing is cached, because a
 * row can carry a staff member's display name.
 */
@RestController
@RequestMapping("/api/staff/v1/audit-events")
@PreAuthorize("hasAuthority('PERM_AUDIT_READ')")
class StaffAuditController {

    private final AuditQueryService audit;

    StaffAuditController(AuditQueryService audit) {
        this.audit = audit;
    }

    @GetMapping
    ResponseEntity<AuditEventPageView> list(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String event,
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) String subjectType,
            @RequestParam(required = false) UUID subjectId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(audit.list(from, to, category, event, actorId, subjectType, subjectId, page, size));
    }
}
