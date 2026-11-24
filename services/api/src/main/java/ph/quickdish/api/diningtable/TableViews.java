package ph.quickdish.api.diningtable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Response bodies of the staff table API. Immutable, and never an entity. They carry no scene token, hash or sealed
 * value: the token leaves the server only inside the downloadable QR code.
 */
public final class TableViews {

    private TableViews() {
    }

    public record TableView(
            UUID id,
            String label,
            boolean active,
            Instant tokenIssuedAt,
            Instant tokenExpiresAt,
            Instant createdAt) {
    }

    /** One page of tables in a fixed order (label, then id). */
    public record TablePage(List<TableView> items, int page, int size, long totalElements, int totalPages) {
    }

    /** A rendered QR code ready to download. */
    public record QrDownload(String fileName, String svg) {
    }
}
