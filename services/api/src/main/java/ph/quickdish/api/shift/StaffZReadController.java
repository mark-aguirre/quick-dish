package ph.quickdish.api.shift;

import java.net.URI;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.ordering.CanonicalUuidDeserializer;
import ph.quickdish.api.shift.ShiftRequests.ZReadCommand;
import ph.quickdish.api.shift.ShiftViews.ZReadPageView;
import ph.quickdish.api.shift.ShiftViews.ZReadView;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The document that closes a business date. Transport only: the restaurant and the manager come from the verified
 * access token, and the body states no figure of any kind — every amount on the document is computed by the server
 * from stored rows.
 */
@RestController
class StaffZReadController {

    private final ZReadService zReads;

    StaffZReadController(ZReadService zReads) {
        this.zReads = zReads;
    }

    @PostMapping(path = "/api/staff/v1/z-reads", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ZReadView> takeZRead(@RequestBody ZReadBody body) {
        ZReadService.Taken taken = zReads.take(body.toCommand());
        if (taken.replayed()) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(taken.read());
        }
        return ResponseEntity.created(URI.create("/api/staff/v1/z-reads/" + taken.read().zReadId()))
                .cacheControl(CacheControl.noStore())
                .body(taken.read());
    }

    @GetMapping("/api/staff/v1/z-reads")
    ResponseEntity<ZReadPageView> listZReads(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(zReads.list(from, to, page, size));
    }

    @GetMapping("/api/staff/v1/z-reads/{zReadId}")
    ResponseEntity<ZReadView> getZRead(@PathVariable UUID zReadId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(zReads.get(zReadId));
    }

    /** The request key, and the date this read closes. Nothing else. */
    record ZReadBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {

        ZReadCommand toCommand() {
            return new ZReadCommand(clientRequestId, businessDate);
        }
    }
}
