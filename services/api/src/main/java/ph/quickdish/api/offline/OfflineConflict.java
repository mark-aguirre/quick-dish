package ph.quickdish.api.offline;

import java.util.Map;
import java.util.Optional;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * Why one queued act could not become a sale, as the stable code a manager's screen branches on.
 *
 * <p>Each case the cashier feature-gap audit names has exactly one code, and this is the one place a refusal from
 * another feature is translated into it. The translation is by problem code rather than by message, so a reworded
 * sentence can never change what a conflict screen shows.
 *
 * <ul>
 *   <li>{@code STOCK_UNAVAILABLE} — the dish the act sold has run out or been switched off since.</li>
 *   <li>{@code PROMOTION_LAPSED} — the campaign it priced against has ended, been paused, or run out of budget or
 *       redemptions.</li>
 *   <li>{@code CLAIM_NEEDS_VERIFICATION} — a Senior Citizen or PWD claim still needs somebody to see the ID card,
 *       and the amount would move once they do.</li>
 *   <li>{@code RECEIPT_ALREADY_ISSUED} — a receipt for that bill has already been handed over, so a second
 *       document would restate a sale that is closed.</li>
 *   <li>{@code SHIFT_CLOSED_ELSEWHERE} — the drawer was counted and closed, or the day was filed, while this
 *       terminal was offline.</li>
 *   <li>{@code SNAPSHOT_UNKNOWN} and {@code SNAPSHOT_RETIRED} — the catalog the act was priced against is not one
 *       this server issued, or is no longer current.</li>
 *   <li>{@code SUBJECT_ALREADY_SETTLED} — the bill had already been paid, or what it owes moved under the
 *       terminal.</li>
 * </ul>
 *
 * <p>A refusal this table does not name leaves the command {@code QUEUED} rather than guessing a code: an act the
 * server cannot decide is one a person still has to, and it keeps holding the shift close until they do.
 */
final class OfflineConflict {

    /**
     * Every refusal that has a settled meaning for a queued act, by the problem code its feature already answers
     * with. The codes are the ones in {@code CashRules}, {@code ShiftRules}, {@code OrderRules} and
     * {@code TabRules}, so a case a feature stops producing simply stops appearing here.
     */
    private static final Map<String, OfflineConflictCode> BY_PROBLEM_CODE = Map.ofEntries(
            // The sale itself cannot be made any more: the dish is gone or the whole order is unsellable.
            Map.entry("product-sold-out", OfflineConflictCode.STOCK_UNAVAILABLE),
            Map.entry("staff-order-not-available", OfflineConflictCode.STOCK_UNAVAILABLE),
            // The drawer or the day moved on without this terminal.
            Map.entry("shift-not-open", OfflineConflictCode.SHIFT_CLOSED_ELSEWHERE),
            Map.entry("shift-not-closable", OfflineConflictCode.SHIFT_CLOSED_ELSEWHERE),
            Map.entry("shift-open", OfflineConflictCode.SHIFT_CLOSED_ELSEWHERE),
            Map.entry("business-day-locked", OfflineConflictCode.SHIFT_CLOSED_ELSEWHERE),
            Map.entry("invoice-series-locked", OfflineConflictCode.SHIFT_CLOSED_ELSEWHERE),
            // The bill is settled, or what it owes is no longer the figure the till was holding.
            Map.entry("payment-already-settled", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("order-already-paid", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("cash-not-collectable", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("cash-amount-changed", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("overpayment-refused", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("order-changed", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("order-amended", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("order-cancelled", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("tab-share-not-payable", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("tab-overpayment", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("tab-closed", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            Map.entry("tab-not-open", OfflineConflictCode.SUBJECT_ALREADY_SETTLED),
            // The snapshot gates, which the sync checks itself and a delegate may also answer.
            Map.entry("snapshot-unknown", OfflineConflictCode.SNAPSHOT_UNKNOWN),
            Map.entry("snapshot-retired", OfflineConflictCode.SNAPSHOT_RETIRED),
            Map.entry("snapshot-required", OfflineConflictCode.SNAPSHOT_RETIRED));

    private OfflineConflict() {
    }

    /**
     * The code this refusal means for a queued act, or empty when the server cannot settle the act on its own —
     * a drawer movement that needs a manager's grant, for instance, which stays queued until a manager syncs it.
     */
    static Optional<OfflineConflictCode> codeFor(ApiProblemException refusal) {
        String problemCode = refusal.problemCode();
        if (problemCode == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_PROBLEM_CODE.get(problemCode));
    }
}
