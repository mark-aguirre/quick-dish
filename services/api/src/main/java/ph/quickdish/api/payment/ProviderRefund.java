package ph.quickdish.api.payment;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * What the provider said about one refund. It is validated on construction, so an answer this product cannot make
 * sense of is a retryable gateway failure instead of a row written as a success: the refund then stays requested
 * and the safety net reads the payment's refunds rather than guessing.
 *
 * <p>Its {@code toString} prints the status and the amount only. The claim link in particular is a bearer
 * capability belonging to the diner, so it never reaches a log, an error message or a metric.
 *
 * @param status never {@link RefundStatus#REQUESTED}: that is this product's own "no answer yet", not an answer.
 *        The provider's two waiting values both arrive as {@link RefundStatus#PENDING}
 * @param claimLink the link one rail returns for the diner to claim the money with, and null for every other
 */
public record ProviderRefund(String providerRefundId, RefundStatus status, long amountCentavos, String claimLink) {

    private static final Pattern REFUND_ID = Pattern.compile("(rf|ref)_[A-Za-z0-9_]{8,100}");
    private static final int CLAIM_LINK_MAX = 512;

    public ProviderRefund {
        Objects.requireNonNull(status, "status");
        if (status == RefundStatus.REQUESTED) {
            throw new IllegalArgumentException("A provider answer is a decision, not a request");
        }
        if (providerRefundId == null || !REFUND_ID.matcher(providerRefundId).matches()) {
            throw new IllegalArgumentException("A provider refund id is not in the provider's documented shape");
        }
        if (amountCentavos <= 0) {
            throw new IllegalArgumentException("A provider refund amount is positive");
        }
        if (claimLink != null && !isSafeClaimLink(claimLink)) {
            throw new IllegalArgumentException("A refund claim link is not a safe absolute https URL");
        }
    }

    /**
     * The provider's four documented refund statuses as this product's three. Both waiting values carry the same
     * instruction here (wait, then read again), so both become {@link RefundStatus#PENDING}; a fifth value is not
     * an answer this product can act on and comes back as null, which every caller turns into an unsafe answer.
     */
    static RefundStatus statusOf(String providerStatus) {
        if (providerStatus == null) {
            return null;
        }
        return switch (providerStatus.toLowerCase(Locale.ROOT)) {
            case "succeeded" -> RefundStatus.SUCCEEDED;
            case "pending", "processing" -> RefundStatus.PENDING;
            case "failed" -> RefundStatus.FAILED;
            default -> null;
        };
    }

    private static boolean isSafeClaimLink(String link) {
        return link.length() <= CLAIM_LINK_MAX
                && link.toLowerCase(Locale.ROOT).startsWith("https://")
                && link.chars().noneMatch(character -> character <= 0x20 || character >= 0x7F);
    }

    @Override
    public String toString() {
        return "ProviderRefund[status=%s, amountCentavos=%d]".formatted(status, amountCentavos);
    }
}
