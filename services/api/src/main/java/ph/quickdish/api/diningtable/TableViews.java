package ph.quickdish.api.diningtable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Staff table and chair response bodies. No response exposes plaintext token material. */
public final class TableViews {

    private TableViews() {
    }

    public record ChairView(
            UUID id,
            String label,
            int displayOrder,
            boolean orderingEnabled,
            String internalNote,
            boolean archived,
            Instant tokenIssuedAt,
            Instant tokenExpiresAt,
            Instant createdAt) {
    }

    public record TableView(
            UUID id,
            String label,
            boolean active,
            Instant tokenIssuedAt,
            Instant tokenExpiresAt,
            Instant createdAt,
            int chairCount,
            int enabledChairCount,
            List<ChairView> chairs) {
    }

    public record TablePage(List<TableView> items, int page, int size, long totalElements, int totalPages) {
    }

    public record QrDownload(String fileName, String svg) {
    }

    public record OrderingLink(String url) {
    }
}
