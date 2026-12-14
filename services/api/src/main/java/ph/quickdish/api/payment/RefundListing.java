package ph.quickdish.api.payment;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One page of the refunds a provider holds for one payment. The safety net follows {@code hasMore} until it is
 * false, because the provider's own default page size is no larger than this product's per-order refund cap, so a
 * payment at the cap could otherwise be read short.
 *
 * <p>Each entry carries the refund id this product sent as metadata when it created it, because that is the exact
 * key the safety net matches on: two refunds of one payment for the same amount are otherwise indistinguishable,
 * which is precisely the case where a wrong match would refund twice.
 *
 * <p>Its {@code toString} prints the sizes only: the entries carry provider identifiers and possibly a claim link.
 */
public record RefundListing(List<Entry> entries, boolean hasMore) {

    public RefundListing {
        entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
    }

    /**
     * One listed refund.
     *
     * @param quickdishRefundId the refund row this product named in the provider's metadata, or null for a refund
     *        it did not create (one made in the provider's own dashboard) or one whose metadata was stripped
     */
    public record Entry(ProviderRefund refund, UUID quickdishRefundId) {

        public Entry {
            Objects.requireNonNull(refund, "refund");
        }

        @Override
        public String toString() {
            return "Entry[refund=%s]".formatted(refund);
        }
    }

    /** The provider holds no refunds for this payment. */
    public static RefundListing empty() {
        return new RefundListing(List.of(), false);
    }

    @Override
    public String toString() {
        return "RefundListing[entries=%d, hasMore=%s]".formatted(entries.size(), hasMore);
    }
}
