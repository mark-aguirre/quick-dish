package ph.quickdish.api.offline;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What the offline routes answer with. Nothing here carries a diner's name, a payment provider identifier or a
 * figure a terminal claimed as if the server had accepted it: an amount becomes an amount this product has
 * accepted only on the {@code payments} and {@code cash_movements} rows a sync writes.
 */
public final class OfflineViews {

    private OfflineViews() {
    }

    /**
     * The catalog a terminal may price against while it cannot reach the API. The signature is deliberately absent:
     * it is the server's own and is checked by the server alone, so no verification key ships to a browser.
     */
    public record CatalogSnapshotView(long version, String digest, Instant issuedAt, SnapshotDocument document) {
    }

    /**
     * What the register may sell and at what price, as the server produced it. The terminal stores it and replays
     * it; it never recomputes a price this document does not state.
     */
    public record SnapshotDocument(long menuVersion, List<SnapshotCategory> categories,
            List<SnapshotPromotion> promotions) {
    }

    public record SnapshotCategory(UUID id, String name, List<SnapshotProduct> products) {
    }

    /**
     * One dish, with the two facts an offline bill cannot be computed without: how it is taxed, and whether a
     * Senior Citizen or PWD discount may be claimed against it.
     */
    public record SnapshotProduct(UUID id, String name, long priceCentavos, String taxTreatment,
            boolean statutoryDiscountEligible, List<SnapshotModifierGroup> modifierGroups) {
    }

    public record SnapshotModifierGroup(UUID id, String name, int minSelections, int maxSelections,
            boolean required, List<SnapshotModifierOption> options) {
    }

    public record SnapshotModifierOption(UUID id, String name, long priceDeltaCentavos) {
    }

    /**
     * One campaign that was running when the snapshot was issued, as a terminal may describe it. A promotion that
     * lapses while the terminal is offline is caught when the act priced against it is replayed, which is the one
     * place the server can tell.
     */
    public record SnapshotPromotion(String name, String type, String offer, String appliesTo, boolean activeNow,
            Instant endsAt) {
    }

    /** What happened to one command of a batch. {@code QUEUED} means the server could not decide it yet. */
    public record OfflineCommandResultView(UUID id, OfflineCommandState state, OfflineConflictCode conflictCode,
            Instant appliedAt) {
    }

    /**
     * The batch, command by command. It is never all-or-nothing: one act that cannot be applied does not hold up
     * the rest, which is what keeps a night of offline sales from failing on a single lapsed promotion.
     *
     * @param unsyncedCount how many commands for this register are still queued after the batch, which is the
     *        count the console shell shows and the gate that holds a shift close and the Z-read
     */
    public record OfflineSyncResultView(int appliedCount, int rejectedCount,
            List<OfflineCommandResultView> results, long unsyncedCount) {
    }

    /**
     * One refused act, for the manager who decides what to do about the sale it describes. It took no money and
     * wrote nothing.
     *
     * @param occurredAt when the cashier confirmed it at the till, by the terminal's own clock. It is recorded as
     *        stated and decides no business date, receipt number or shift
     * @param summary a short, server-written description built from this restaurant's own rows and the figures
     *        the terminal recorded. It never carries a diner's name
     */
    public record OfflineConflictView(UUID id, UUID registerId, String registerName, OfflineCommandKind kind,
            OfflineConflictCode conflictCode, Instant occurredAt, Instant createdAt, String summary) {
    }

    public record OfflineConflictPageView(List<OfflineConflictView> items, int page, int size, long totalElements,
            int totalPages) {
    }
}
