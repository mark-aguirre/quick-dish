package ph.quickdish.api.tenant;

import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.tenant.RestaurantSettingsRequests.PauseRequest;
import ph.quickdish.api.tenant.RestaurantSettingsRequests.SettingsRequest;
import ph.quickdish.api.tenant.RestaurantSettingsViews.OrderingStateView;
import ph.quickdish.api.tenant.RestaurantSettingsViews.SettingsView;

/**
 * HTTP transport for a restaurant's own settings. Restaurant administrators (ADMIN) only: the document includes the
 * restaurant's payment configuration, which is financial administration, so KITCHEN staff get 403. The restaurant
 * comes from the access token alone; nothing in a request can select another one. Nothing here is cached.
 */
@RestController
@RequestMapping("/api/staff/v1/settings")
class StaffRestaurantSettingsController {

    private final RestaurantSettingsService settings;

    StaffRestaurantSettingsController(RestaurantSettingsService settings) {
        this.settings = settings;
    }

    @PreAuthorize("hasAuthority('PERM_SETTINGS_READ')")
    @GetMapping
    ResponseEntity<SettingsView> read() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.read());
    }

    @PreAuthorize("hasAuthority('PERM_SETTINGS_WRITE')")
    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<SettingsView> replace(@Valid @RequestBody SettingsRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.replace(request));
    }

    @PreAuthorize("hasAuthority('PERM_ORDERING_PAUSE')")
    @PostMapping("/ordering/pause")
    ResponseEntity<OrderingStateView> pause(@Valid @RequestBody(required = false) PauseRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(settings.pause(request == null ? null : request.note()));
    }

    @PreAuthorize("hasAuthority('PERM_ORDERING_PAUSE')")
    @PostMapping("/ordering/resume")
    ResponseEntity<OrderingStateView> resume() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.resume());
    }
}
