package ph.quickdish.api.payment;

import java.util.List;
import java.util.Objects;

/**
 * One page of the refunds a provider holds for one payment. The safety net follows {@code hasMore} until it is
 * false, because the provider's own default page size is no larger than this product's per-order refund cap, so a
 * payment at the cap could otherwise be read short.
 *
 * <p>Its {@code toString} prints the sizes only: the entries carry provider identifiers and possibly a claim link.
 */
public record RefundListing(List<ProviderRefund> refunds, boolean hasMore) {

    public RefundListing {
        refunds = List.copyOf(Objects.requireNonNull(refunds, "refunds"));
    }

    /** The provider holds no refunds for this payment. */
    public static RefundListing empty() {
        return new RefundListing(List.of(), false);
    }

    @Override
    public String toString() {
        return "RefundListing[refunds=%d, hasMore=%s]".formatted(refunds.size(), hasMore);
    }
}
