package ph.quickdish.api.discount;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Optimistic-concurrency request bodies for staff claim decisions. */
public final class DiscountClaimRequests {
    private DiscountClaimRequests() {
    }

    public record VerifyRequest(@NotNull @Min(0) Long expectedVersion) {
    }

    public record RejectRequest(
            @NotNull @Min(0) Long expectedVersion,
            @NotBlank @Size(max = 500) String reason) {
    }
}
