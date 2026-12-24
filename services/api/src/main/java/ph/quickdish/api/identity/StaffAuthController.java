package ph.quickdish.api.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.common.security.ClientIpResolver;
import ph.quickdish.api.identity.StaffDirectoryRequests.InvitationAcceptRequest;
import ph.quickdish.api.identity.StaffDirectoryRequests.PasswordResetConfirmRequest;
import ph.quickdish.api.identity.StaffDirectoryRequests.PasswordResetRequest;

/**
 * Staff authentication endpoints. Sign-in, refresh and sign-out are called by the Next.js BFF, never by the
 * browser: the session they return holds both tokens. The three credential routes (accepting an invitation,
 * asking for a password reset, completing one) are also reached through the BFF, from pages a person can open
 * without a session. Transport only: field validation, the trusted client address, and
 * {@code Cache-Control: no-store} on every response.
 */
@RestController
@RequestMapping("/api/staff/v1/auth")
class StaffAuthController {
    private final StaffAuthService auth;
    private final StaffCredentialService credentials;
    private final ClientIpResolver clientIps;

    StaffAuthController(StaffAuthService auth, StaffCredentialService credentials, ClientIpResolver clientIps) {
        this.auth = auth;
        this.credentials = credentials;
        this.clientIps = clientIps;
    }

    @PostMapping("/signup")
    ResponseEntity<StaffSession> signup(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody SignupRequest request,
            HttpServletRequest http) {
        StaffSession session = auth.signup(idempotencyKey, request.restaurantSlug(), request.restaurantName(),
                request.email(), request.displayName(), request.password(), clientIps.resolve(http));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(session);
    }

    @PostMapping("/login")
    ResponseEntity<StaffSession> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        StaffSession session = auth.login(
                request.restaurantSlug(), request.email(), request.password(), clientIps.resolve(http));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(session);
    }

    @PostMapping("/refresh")
    ResponseEntity<StaffSession> refresh(@Valid @RequestBody RefreshRequest request) {
        StaffSession session = auth.refresh(request.restaurantSlug(), request.refreshToken());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(session);
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@Valid @RequestBody RefreshRequest request) {
        auth.logout(request.restaurantSlug(), request.refreshToken());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    /** Sets an invited member's first password. It does not start a session: the person signs in afterwards. */
    @PostMapping("/invitation/accept")
    ResponseEntity<Void> acceptInvitation(@Valid @RequestBody InvitationAcceptRequest request) {
        credentials.acceptInvitation(request.restaurantSlug(), request.token(), request.password());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    /**
     * Asks for a password-reset link. Always 202, whatever the restaurant code and email are, so the answer
     * cannot be used to find out which accounts exist.
     */
    @PostMapping("/password-reset")
    ResponseEntity<Void> requestPasswordReset(@Valid @RequestBody PasswordResetRequest request,
            HttpServletRequest http) {
        credentials.requestPasswordReset(request.restaurantSlug(), request.email(), clientIps.resolve(http));
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    /** Sets a new password from a reset link and ends every earlier session of that account. */
    @PostMapping("/password-reset/confirm")
    ResponseEntity<Void> confirmPasswordReset(@Valid @RequestBody PasswordResetConfirmRequest request) {
        credentials.confirmPasswordReset(request.restaurantSlug(), request.token(), request.password());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    /**
     * Reopens a locked terminal for the member already signed in. Unlike every route above it, this one needs a
     * session: the lock kept it, so the member is already identified and the code only proves they are still the
     * person standing at the terminal. The answer is the profile that session already held.
     */
    @PostMapping("/unlock")
    @PreAuthorize("hasAuthority('PERM_TERMINAL_UNLOCK')")
    ResponseEntity<StaffProfile> unlockTerminal(@Valid @RequestBody TerminalUnlockRequest request) {
        StaffProfile profile = auth.unlockTerminal(request.clientRequestId(), request.code());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profile);
    }

    /** The member's own terminal code. Never logged and never echoed, exactly like a password. */
    record TerminalUnlockRequest(@NotNull UUID clientRequestId,
            @NotBlank @Pattern(regexp = "^[0-9]{4,12}$") String code) {
        @Override
        public String toString() {
            return "TerminalUnlockRequest[code=<redacted>]";
        }
    }

    record SignupRequest(
            @NotBlank @Size(max = 120) String restaurantName,
            @NotBlank @Size(min = 3, max = 63) String restaurantSlug,
            @NotBlank @Size(max = 120) String displayName,
            @NotBlank @Size(max = 254) String email,
            @NotBlank @Size(min = 12, max = 128) String password) {
        @Override
        public String toString() {
            return "SignupRequest[restaurantSlug=%s, email=%s, password=<redacted>]"
                    .formatted(restaurantSlug, email);
        }
    }

    record LoginRequest(
            @NotBlank @Size(max = 100) String restaurantSlug,
            @NotBlank @Size(max = 300) String email,
            @NotBlank @Size(max = 512) String password) {
        @Override
        public String toString() {
            return "LoginRequest[restaurantSlug=%s, email=%s, password=<redacted>]".formatted(restaurantSlug, email);
        }
    }

    record RefreshRequest(
            @NotBlank @Size(max = 100) String restaurantSlug,
            @NotBlank @Size(max = 256) String refreshToken) {
        @Override
        public String toString() {
            return "RefreshRequest[restaurantSlug=%s, refreshToken=<redacted>]".formatted(restaurantSlug);
        }
    }
}
