package ph.quickdish.api.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.common.security.ClientIpResolver;

/**
 * Staff authentication endpoints. They are called by the Next.js BFF, never by the browser: the session
 * they return holds both tokens. Transport only: field validation, the trusted client address, and
 * {@code Cache-Control: no-store} on every response that carries a token.
 */
@RestController
@RequestMapping("/api/staff/v1/auth")
class StaffAuthController {
    private final StaffAuthService auth;
    private final ClientIpResolver clientIps;

    StaffAuthController(StaffAuthService auth, ClientIpResolver clientIps) {
        this.auth = auth;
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
