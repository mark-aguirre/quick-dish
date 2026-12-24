package ph.quickdish.api.offline;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.offline.OfflineSyncService.CommandSubmission;
import ph.quickdish.api.offline.OfflineSyncService.SyncCommand;
import ph.quickdish.api.offline.OfflineViews.CatalogSnapshotView;
import ph.quickdish.api.offline.OfflineViews.OfflineConflictPageView;
import ph.quickdish.api.offline.OfflineViews.OfflineSyncResultView;
import ph.quickdish.api.ordering.CanonicalUuidDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The three offline routes: fetch the signed catalog a terminal may trade from, replay what it queued, and review
 * what the server refused. Transport only — the restaurant comes from the verified access token.
 *
 * <p>Nothing here is cached. A terminal about to lose the network needs the catalog as it stands this second, a
 * sync's answer is the one fact a cashier is waiting on, and a conflict list is a work queue.
 */
@RestController
class StaffOfflineController {

    private final CatalogSnapshotService snapshots;
    private final OfflineSyncService sync;

    StaffOfflineController(CatalogSnapshotService snapshots, OfflineSyncService sync) {
        this.snapshots = snapshots;
        this.sync = sync;
    }

    @GetMapping("/api/staff/v1/offline/catalog-snapshot")
    ResponseEntity<CatalogSnapshotView> getCatalogSnapshot() {
        return noStore(snapshots.current());
    }

    @PostMapping(path = "/api/staff/v1/offline/commands", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<OfflineSyncResultView> syncOfflineCommands(@RequestBody SyncBody body) {
        return noStore(sync.sync(body.toCommand()));
    }

    @GetMapping("/api/staff/v1/offline/conflicts")
    ResponseEntity<OfflineConflictPageView> listOfflineConflicts(@RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return noStore(sync.conflicts(page, size));
    }

    /** A batch of queued acts for one register, all priced against one catalog. */
    record SyncBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID registerId, Long snapshotVersion,
            List<CommandBody> commands) {

        SyncCommand toCommand() {
            return new SyncCommand(clientRequestId, registerId,
                    snapshotVersion == null ? 0L : snapshotVersion,
                    commands == null ? List.of() : commands.stream().map(CommandBody::toSubmission).toList());
        }
    }

    /**
     * One act, with the id the terminal generated when the cashier confirmed it. The payload is carried as the
     * terminal wrote it and is read by the service as the shape its kind means.
     */
    record CommandBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID id,
            OfflineCommandKind kind, Long snapshotVersion, Map<String, Object> payload, Instant occurredAt) {

        CommandSubmission toSubmission() {
            return new CommandSubmission(id, kind, snapshotVersion == null ? 0L : snapshotVersion,
                    payload == null ? Map.of() : payload, occurredAt);
        }
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
