package ph.quickdish.api.identity;

import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.identity.OverrideRequests.ManagerOverrideRequest;
import ph.quickdish.api.identity.OverrideViews.GrantOutcome;
import ph.quickdish.api.identity.OverrideViews.ManagerOverrideGrantView;

/**
 * HTTP transport for manager overrides. Any signed-in member may ask, with their own access token: the service
 * judges the manager's credentials, status and permissions, and a member who could not reach this route could
 * never be approved for anything. There is no class-level permission for that reason.
 *
 * <p>The {@code 201} carries the token once; a replayed {@code clientRequestId} answers {@code 200} with the grant
 * that key already minted and no token. Nothing here is cached, and the token appears in no log line, metric,
 * error message or later response.
 */
@RestController
@RequestMapping("/api/staff/v1/overrides")
class StaffOverrideController {

    private final OverrideService overrides;

    StaffOverrideController(OverrideService overrides) {
        this.overrides = overrides;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ManagerOverrideGrantView> request(@Valid @RequestBody ManagerOverrideRequest request) {
        GrantOutcome outcome = overrides.request(request);
        return ResponseEntity.status(outcome.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(outcome.grant());
    }
}
