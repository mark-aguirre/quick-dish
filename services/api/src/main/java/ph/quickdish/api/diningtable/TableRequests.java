package ph.quickdish.api.diningtable;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Staff request bodies. Restaurant, token text, and ownership ids always come from authenticated server state. */
public final class TableRequests {

    private TableRequests() {
    }

    public record CreateTableRequest(
            @NotBlank @Size(max = TableRules.LABEL_MAX) String label,
            @Size(min = ChairRules.MIN_PER_TABLE, max = ChairRules.MAX_PER_TABLE) List<String> chairLabels,
            Instant tokenExpiresAt) {
    }

    public record UpdateTableRequest(
            @Size(max = TableRules.LABEL_MAX) String label,
            Boolean active) {
    }

    public record AddChairRequest(
            @NotBlank @Size(max = ChairRules.LABEL_MAX) String label,
            Boolean orderingEnabled,
            @Size(max = ChairRules.NOTE_MAX) String internalNote) {
    }

    public record UpdateChairRequest(
            @Size(max = ChairRules.LABEL_MAX) String label,
            Boolean orderingEnabled,
            @Size(max = ChairRules.NOTE_MAX) String internalNote) {
    }

    public record ReorderChairsRequest(
            @NotEmpty @Size(max = ChairRules.MAX_PER_TABLE) List<@NotNull UUID> chairIds) {
    }

    public record ArchiveChairsRequest(
            @NotEmpty @Size(max = ChairRules.MAX_PER_TABLE) List<@NotNull UUID> chairIds) {
    }

    public record RegenerateTokenRequest(Instant tokenExpiresAt) {
    }
}
