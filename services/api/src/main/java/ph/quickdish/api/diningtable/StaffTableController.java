package ph.quickdish.api.diningtable;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.diningtable.TableRequests.AddChairRequest;
import ph.quickdish.api.diningtable.TableRequests.ArchiveChairsRequest;
import ph.quickdish.api.diningtable.TableRequests.CreateTableRequest;
import ph.quickdish.api.diningtable.TableRequests.RegenerateTokenRequest;
import ph.quickdish.api.diningtable.TableRequests.ReorderChairsRequest;
import ph.quickdish.api.diningtable.TableRequests.UpdateChairRequest;
import ph.quickdish.api.diningtable.TableRequests.UpdateTableRequest;
import ph.quickdish.api.diningtable.TableViews.ChairView;
import ph.quickdish.api.diningtable.TableViews.OrderingLink;
import ph.quickdish.api.diningtable.TableViews.QrDownload;
import ph.quickdish.api.diningtable.TableViews.TablePage;
import ph.quickdish.api.diningtable.TableViews.TableView;

/** HTTP transport for tenant-scoped table and chair administration. */
@RestController
@RequestMapping("/api/staff/v1/tables")
// Every method below names its own permission; this is the class default, so a method added later fails closed on
// the narrowest of them rather than inheriting a role name the matrix no longer uses.
@PreAuthorize("hasAuthority('PERM_TABLE_TOKEN_REGENERATE')")
class StaffTableController {

    private static final String TABLES = "/api/staff/v1/tables/";
    private static final MediaType SVG = MediaType.parseMediaType("image/svg+xml");

    private final TableService tables;
    private final ChairService chairs;

    StaffTableController(TableService tables, ChairService chairs) {
        this.tables = tables;
        this.chairs = chairs;
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_READ')")
    @GetMapping
    TablePage list(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "" + TableRules.DEFAULT_PAGE_SIZE) @Min(1)
            @Max(TableRules.MAX_PAGE_SIZE) int size) {
        return tables.list(page, size);
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @PostMapping
    ResponseEntity<TableView> create(@Valid @RequestBody CreateTableRequest request) {
        TableView created = tables.create(request);
        return ResponseEntity.created(URI.create(TABLES + created.id())).cacheControl(CacheControl.noStore())
                .body(created);
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @PatchMapping("/{tableId}")
    TableView update(@PathVariable UUID tableId, @Valid @RequestBody UpdateTableRequest request) {
        return tables.update(tableId, request);
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_READ')")
    @GetMapping("/{tableId}/chairs")
    List<ChairView> listChairs(@PathVariable UUID tableId) {
        return chairs.list(tableId);
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @PostMapping("/{tableId}/chairs")
    ResponseEntity<ChairView> addChair(@PathVariable UUID tableId, @Valid @RequestBody AddChairRequest request) {
        ChairView created = chairs.add(tableId, request);
        return ResponseEntity.created(URI.create(TABLES + tableId + "/chairs/" + created.id()))
                .cacheControl(CacheControl.noStore()).body(created);
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @PatchMapping("/{tableId}/chairs/{chairId}")
    ChairView updateChair(@PathVariable UUID tableId, @PathVariable UUID chairId,
            @Valid @RequestBody UpdateChairRequest request) {
        return chairs.update(tableId, chairId, request);
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @PostMapping("/{tableId}/chairs/reorder")
    List<ChairView> reorderChairs(@PathVariable UUID tableId,
            @Valid @RequestBody ReorderChairsRequest request) {
        return chairs.reorder(tableId, request);
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @PostMapping("/{tableId}/chairs/archive")
    List<ChairView> archiveChairs(@PathVariable UUID tableId,
            @Valid @RequestBody ArchiveChairsRequest request) {
        return chairs.archive(tableId, request);
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_TOKEN_REGENERATE')")
    @PostMapping("/{tableId}/chairs/{chairId}/regenerate-token")
    ResponseEntity<ChairView> regenerateChairToken(@PathVariable UUID tableId, @PathVariable UUID chairId,
            @Valid @RequestBody(required = false) RegenerateTokenRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(chairs.regenerateToken(tableId, chairId, request));
    }

    // The three scene reads below hand the caller a working ordering credential, so they name
    // TABLE_SCENE_READ rather than TABLE_READ: anyone holding a scene token can order on the public API.
    @PreAuthorize("hasAuthority('PERM_TABLE_SCENE_READ')")
    @GetMapping("/{tableId}/chairs/{chairId}/qr.svg")
    ResponseEntity<String> downloadChairQr(@PathVariable UUID tableId, @PathVariable UUID chairId) {
        return qrResponse(chairs.qr(tableId, chairId));
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_SCENE_READ')")
    @GetMapping("/{tableId}/chairs/{chairId}/ordering-link")
    ResponseEntity<OrderingLink> chairOrderingLink(@PathVariable UUID tableId, @PathVariable UUID chairId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(chairs.orderingLink(tableId, chairId));
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_TOKEN_REGENERATE')")
    @PostMapping("/{tableId}/regenerate-token")
    ResponseEntity<TableView> regenerateToken(@PathVariable UUID tableId,
            @Valid @RequestBody(required = false) RegenerateTokenRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(tables.regenerateToken(tableId, request));
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_SCENE_READ')")
    @GetMapping("/{tableId}/qr.svg")
    ResponseEntity<String> downloadQr(@PathVariable UUID tableId) {
        return qrResponse(tables.qr(tableId));
    }

    private static ResponseEntity<String> qrResponse(QrDownload qr) {
        return ResponseEntity.ok()
                .contentType(SVG)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(qr.fileName()).build().toString())
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .body(qr.svg());
    }
}
