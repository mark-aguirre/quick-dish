package ph.quickdish.api.kitchen;

import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.kitchen.KitchenStationViews.StationListView;
import ph.quickdish.api.kitchen.KitchenStationViews.StationView;

/**
 * The restaurant's kitchen stations. Transport only: the restaurant is never read from the request; it comes from
 * the access token through the service, which also repeats each role check. The list is open to {@code ADMIN} and
 * {@code KITCHEN}; every write is {@code ADMIN} only. Responses are never cached, because the list changes
 * whenever an administrator edits it.
 */
@RestController
@RequestMapping("/api/staff/v1/kitchen/stations")
@PreAuthorize("hasAuthority('PERM_KITCHEN_BOARD')")
class KitchenStationController {

    private static final String STATIONS = "/api/staff/v1/kitchen/stations/";

    private final KitchenStationService stations;

    KitchenStationController(KitchenStationService stations) {
        this.stations = stations;
    }

    @GetMapping
    ResponseEntity<StationListView> list() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(stations.list());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('PERM_KITCHEN_STATION_WRITE')")
    ResponseEntity<StationView> create(@Valid @RequestBody KitchenStationRequest request) {
        StationView created = stations.create(request);
        return ResponseEntity.created(URI.create(STATIONS + created.id()))
                .cacheControl(CacheControl.noStore()).body(created);
    }

    @PutMapping("/{stationId}")
    @PreAuthorize("hasAuthority('PERM_KITCHEN_STATION_WRITE')")
    ResponseEntity<StationView> update(@PathVariable UUID stationId,
            @Valid @RequestBody KitchenStationRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(stations.update(stationId, request));
    }

    @DeleteMapping("/{stationId}")
    @PreAuthorize("hasAuthority('PERM_KITCHEN_STATION_WRITE')")
    ResponseEntity<Void> delete(@PathVariable UUID stationId) {
        stations.delete(stationId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
