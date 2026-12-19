package ph.quickdish.api.kitchen;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ph.quickdish.api.common.tenant.TenantContext;

/**
 * The live kitchen stream ({@code text/event-stream}) for {@code ADMIN} and {@code KITCHEN} staff. The restaurant is
 * the one in the verified access token, so a screen can only ever hear about its own restaurant's orders; the staff
 * member is authenticated when connecting, and the connection ends at the smaller of the configured maximum age and
 * the verified access token's remaining lifetime. A token without at least one millisecond of remaining lifetime is
 * rejected. Every connection starts with {@code snapshot-required}, after
 * which the client reads {@code GET /api/staff/v1/kitchen/orders}; there is no replay ({@code Last-Event-ID} is
 * ignored), because the board read is the recovery path.
 */
@RestController
@RequestMapping("/api/staff/v1/kitchen")
@PreAuthorize("hasAuthority('PERM_KITCHEN_BOARD')")
class KitchenEventController {

    private final TenantOrderEventBroker broker;

    KitchenEventController(TenantOrderEventBroker broker) {
        this.broker = broker;
    }

    @GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> events(@AuthenticationPrincipal Jwt jwt) {
        // The member's own id, so losing access closes this stream and nobody else's.
        SseEmitter emitter = broker.connect(TenantContext.requireTenantId(),
                UUID.fromString(jwt.getSubject()), jwt.getExpiresAt());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache().noStore())
                // Tells nginx-style reverse proxies not to buffer the stream.
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }
}
