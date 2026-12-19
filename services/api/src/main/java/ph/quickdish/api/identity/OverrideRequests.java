package ph.quickdish.api.identity;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** Request bodies of the manager override endpoint. */
public final class OverrideRequests {

    private OverrideRequests() {
    }

    /**
     * A manager's own credentials, typed on the asking member's terminal, to authorise one overridable act. The
     * password is never stored, never logged and never echoed; the bounds here are the contract's, so an
     * oversized body is refused before any password verification is spent on it.
     */
    public record ManagerOverrideRequest(
            @NotBlank @Size(max = 40) String permission,
            @NotBlank @Size(min = 3, max = 254) String managerEmail,
            @NotBlank @Size(min = StaffAccountService.PASSWORD_MIN, max = StaffAccountService.PASSWORD_MAX)
            String managerPassword,
            @NotNull UUID clientRequestId) {
    }
}
