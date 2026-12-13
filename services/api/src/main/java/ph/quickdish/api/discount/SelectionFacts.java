package ph.quickdish.api.discount;

import java.util.List;

/**
 * The claim-free facts one order was priced from: the lines as they were sold, the merchant promotions the order
 * received and where each of them landed. It reuses {@link SelectionInput}'s three nested record types exactly as
 * they are, because the two shapes describe the same rows.
 *
 * <p>It exists because a claim is not a component of the pricing: a no-claim order cannot be represented as a
 * {@link SelectionInput} at all (that record requires a non-null claim status), and a refund prices both claimed
 * and unclaimed orders through the same two selector methods. The claim type therefore travels beside these facts
 * rather than inside them.
 */
public record SelectionFacts(
        List<SelectionInput.SelectionLine> lines,
        List<SelectionInput.SelectionApplication> applications,
        List<SelectionInput.SelectionAdjustment> adjustments) {

    public SelectionFacts {
        lines = List.copyOf(lines);
        applications = List.copyOf(applications);
        adjustments = List.copyOf(adjustments);
    }
}
