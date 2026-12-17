package ph.quickdish.api.tab;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The limits of a tab and the client-readable failures of settling one. Every refusal names a stable problem code
 * the apps branch on, and no message repeats a rejected value or says which of several possible reasons applied
 * when that would disclose another restaurant's data.
 *
 * <p>Not finding a tab, a share or a split is deliberately one sentence with one status: a tab of another
 * restaurant, a tab whose token does not match, a malformed id and an unknown id all answer the same {@code 404},
 * so the route never reveals whether a tab exists.
 */
public final class TabRules {

    /** The most shares one plan may have, which is also what the database and the contract allow. */
    public static final int MAX_SHARES = 20;

    /** The fewest shares a plan that is not a whole-bill plan may have. */
    public static final int MIN_SPLIT_SHARES = 2;

    /** The most assignment entries one plan may carry. */
    public static final int MAX_ASSIGNMENTS = 200;

    private static final String NOT_FOUND_DETAIL = "The requested resource was not found.";

    private TabRules() {
    }

    /** Every way of not holding a tab, a share, a split or a table: one answer, always. */
    public static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
    }

    public static ApiProblemException invalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message);
    }

    public static ApiProblemException unprocessable(String message) {
        return new ApiProblemException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }

    /** A plan is live, so the tab takes no further rounds until it is paid or cancelled. */
    public static ApiProblemException tabSettling() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This table is settling its bill. Pay the shares or cancel the split before ordering again.",
                "tab-settling");
    }

    /** The tab is finished. Ordering at that table again opens a new one. */
    public static ApiProblemException tabClosed() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This tab is closed. Order again to open a new one.", "tab-closed");
    }

    /** The act needs an open tab and this one is settling or closed. */
    public static ApiProblemException tabNotOpen() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This tab is no longer open.", "tab-not-open");
    }

    /** Cancelling served, paid food has to move money, and the path that moves money is the refund path. */
    public static ApiProblemException tabRoundSettled() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "A share covering this round is already paid. Refund the share instead of cancelling the round.",
                "tab-round-settled");
    }

    /** One live plan per tab: a second one would make two answers to "what do I owe?". */
    public static ApiProblemException tabSplitExists() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This tab is already split. Cancel the split before making another one.", "tab-split-exists");
    }

    /**
     * Part of this bill has already been paid, so a fresh plan cannot be priced. A plan prices the whole live
     * bill, and the already-paid shares are not deducted from it, so creating a second one would ask the table to
     * pay the paid portion again. It arises only after a rejected statutory claim reopened a tab someone had
     * already paid a share of; staff settle the remainder from the console.
     */
    public static ApiProblemException tabPartlyPaid() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "Part of this bill has already been paid. Ask a member of staff to settle the rest.",
                "tab-partly-paid");
    }

    /** Once any share is paying or paid, the plan is a settlement in progress. */
    public static ApiProblemException tabSplitPaid() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "Someone is already paying this bill, so the split can no longer be changed.", "tab-split-paid");
    }

    /** The share is void, already paid, or its plan was cancelled. */
    public static ApiProblemException tabShareNotPayable() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This share can no longer be paid. Refresh the bill.", "tab-share-not-payable");
    }

    /** A share priced to nothing for no promotion reason, which is a plan nobody can pay. */
    public static ApiProblemException tabShareNotPayableAmount() {
        return new ApiProblemException(HttpStatus.UNPROCESSABLE_CONTENT,
                "One share of this split has nothing to pay. Choose a different split.", "tab-share-not-payable");
    }

    /** Money was reported that would take the tab past its amount due. Nothing is changed and an operator looks. */
    public static ApiProblemException tabOverpayment() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This bill is already paid in full.", "tab-overpayment");
    }

    /**
     * The ordering mode cannot change while a table is mid-dinner: the tab would be stranded with no screen that
     * can settle it. The message names the tables so the wait is a known one.
     */
    public static ApiProblemException modeChangeBlocked(String tableLabels) {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "You can switch the ordering mode once every tab is closed. Still open: " + tableLabels + ".",
                "tab-mode-change-blocked");
    }

    /** Those units were split between diners, so one dish cannot be refunded against one payment. */
    public static ApiProblemException tabLineShared() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "Those items were split between diners. Refund an amount from one share instead.",
                "tab-line-shared");
    }

    /** The target table of a move already has a bill of its own. */
    public static ApiProblemException tableHasLiveTab(String tableLabel) {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "%s already has an open tab.".formatted(tableLabel), "tab-conflict");
    }

    /** The caller's key already named a different act of this restaurant. */
    public static ApiProblemException requestKeyReused() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This request key was already used for a different request.", "request-key-reused");
    }
}
