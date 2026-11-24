package ph.quickdish.api.diningtable;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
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
import ph.quickdish.api.diningtable.TableRequests.CreateTableRequest;
import ph.quickdish.api.diningtable.TableRequests.RegenerateTokenRequest;
import ph.quickdish.api.diningtable.TableRequests.UpdateTableRequest;
import ph.quickdish.api.diningtable.TableViews.QrDownload;
import ph.quickdish.api.diningtable.TableViews.TablePage;
import ph.quickdish.api.diningtable.TableViews.TableView;

/**
 * Staff table endpoints for the signed-in restaurant's administrators. Transport only: request validation, status
 * codes, headers and the {@code Location} of a new table. The restaurant is never read from the request; it comes
 * from the access token through {@link TableService}. Responses never contain a scene token; the token leaves the
 * server only inside the QR download, which is never cached.
 */
@RestController
@RequestMapping("/api/staff/v1/tables")
@PreAuthorize("hasRole('ADMIN')")
class StaffTableController {

    private static final String TABLES = "/api/staff/v1/tables/";
    private static final MediaType SVG = MediaType.parseMediaType("image/svg+xml");

    private final TableService tables;

    StaffTableController(TableService tables) {
        this.tables = tables;
    }

    @GetMapping
    TablePage list(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "" + TableRules.DEFAULT_PAGE_SIZE) @Min(1)
            @Max(TableRules.MAX_PAGE_SIZE) int size) {
        return tables.list(page, size);
    }

    @PostMapping
    ResponseEntity<TableView> create(@Valid @RequestBody CreateTableRequest request) {
        TableView created = tables.create(request);
        return ResponseEntity.created(URI.create(TABLES + created.id())).cacheControl(CacheControl.noStore())
                .body(created);
    }

    @PatchMapping("/{tableId}")
    TableView update(@PathVariable UUID tableId, @Valid @RequestBody UpdateTableRequest request) {
        return tables.update(tableId, request);
    }

    @PostMapping("/{tableId}/regenerate-token")
    ResponseEntity<TableView> regenerateToken(@PathVariable UUID tableId,
            @Valid @RequestBody(required = false) RegenerateTokenRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(tables.regenerateToken(tableId, request));
    }

    @GetMapping("/{tableId}/qr.svg")
    ResponseEntity<String> downloadQr(@PathVariable UUID tableId) {
        QrDownload qr = tables.qr(tableId);
        return ResponseEntity.ok()
                .contentType(SVG)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(qr.fileName()).build().toString())
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .body(qr.svg());
    }
}
