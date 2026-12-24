package ph.quickdish.api.tenant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.common.security.ConditionalOnOperatorKey;
import ph.quickdish.api.identity.DemoExperience;
import ph.quickdish.api.identity.StaffAccount;

/**
 * Operator-only provisioning API. It exists only when {@code QUICKDISH_OPERATOR_KEY} is configured
 * and is guarded by {@code OperatorKeyFilter}. It is transport only: validation of shape,
 * delegation to the application services, and DTO mapping. No response contains a secret.
 */
@RestController
@ConditionalOnOperatorKey
@RequestMapping("/api/internal/v1/restaurants")
class InternalRestaurantController {

    private static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private final RestaurantProvisioningService provisioning;
    private final PaymentCredentialService paymentCredentials;

    InternalRestaurantController(
            RestaurantProvisioningService provisioning, PaymentCredentialService paymentCredentials) {
        this.provisioning = provisioning;
        this.paymentCredentials = paymentCredentials;
    }

    @PostMapping
    ResponseEntity<RestaurantResponse> provision(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ProvisionRequest request) {
        ProvisionedRestaurant result = provisioning.provision(new ProvisionRestaurantCommand(
                idempotencyKey, request.slug(), request.name(), request.admin().email(),
                request.admin().displayName(), request.admin().password()));
        RestaurantResponse body = RestaurantResponse.from(result);
        if (result.replayed()) {
            return ResponseEntity.ok().header(REPLAYED_HEADER, "true").body(body);
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/api/internal/v1/restaurants/" + result.id()))
                .body(body);
    }

    /**
     * Creates or updates one of the restaurant's public read-only demo visitors. Idempotent by email: a repeat
     * sets the password again and leaves the account active with the requested experience's role set. The roles
     * are not a field of the body — the identity service picks them from a fixed list keyed by {@code experience}
     * — so this route cannot mint an administrator.
     */
    @PutMapping("/{restaurantId}/demo-visitor")
    DemoVisitorResponse putDemoVisitor(
            @PathVariable UUID restaurantId, @Valid @RequestBody DemoVisitorRequest request) {
        return DemoVisitorResponse.from(provisioning.upsertDemoVisitor(
                restaurantId, request.email(), request.displayName(), request.password(),
                request.resolvedExperience()));
    }

    @PutMapping("/{restaurantId}/paymongo-credentials")
    PaymentCredentialsResponse storeCredentials(
            @PathVariable UUID restaurantId, @Valid @RequestBody PaymentCredentialsRequest request) {
        return PaymentCredentialsResponse.from(paymentCredentials.store(new StorePaymentCredentialsCommand(
                restaurantId, request.environment(), request.secretKey(), request.webhookEndpointId(),
                request.webhookSecret(), request.enabledMethods())));
    }

    // ------------------------------------------------------------------ request DTOs

    record ProvisionRequest(
            @NotBlank @Size(max = 100) String slug,
            @NotBlank @Size(max = 200) String name,
            @NotNull @Valid AdminRequest admin) {
    }

    record AdminRequest(
            @NotBlank @Size(max = 300) String email,
            @NotBlank @Size(max = 200) String displayName,
            @NotBlank @Size(max = 512) String password) {

        @Override
        public String toString() {
            return "AdminRequest[email=%s, password=<redacted>]".formatted(email);
        }
    }

    /**
     * The demo visitor's sign-in details. There is no roles field: the role set is fixed by the server, and the
     * only thing the operator may choose is which of the three named experiences it provisions. An absent
     * {@code experience} means {@code FULL}, so a caller written before the chooser existed is unchanged.
     */
    record DemoVisitorRequest(
            @NotBlank @Size(max = 254) String email,
            @NotBlank @Size(max = 120) String displayName,
            @NotBlank @Size(min = 12, max = 128) String password,
            @Pattern(regexp = "FULL|CASHIER|KITCHEN") String experience) {

        DemoExperience resolvedExperience() {
            return experience == null ? DemoExperience.FULL : DemoExperience.valueOf(experience);
        }

        @Override
        public String toString() {
            return "DemoVisitorRequest[email=%s, experience=%s, password=<redacted>]".formatted(email, experience);
        }
    }

    record PaymentCredentialsRequest(
            @NotBlank @Size(max = 16) String environment,
            @NotBlank @Size(max = 256) String secretKey,
            @NotBlank @Size(max = 100) String webhookEndpointId,
            @NotBlank @Size(max = 256) String webhookSecret,
            @NotEmpty @Size(max = 8) List<@NotBlank @Size(max = 32) String> enabledMethods) {

        @Override
        public String toString() {
            return "PaymentCredentialsRequest[environment=%s, secrets=<redacted>]".formatted(environment);
        }
    }

    // ------------------------------------------------------------------ response DTOs

    record RestaurantResponse(UUID id, String slug, String name, boolean active, AdminResponse admin) {

        static RestaurantResponse from(ProvisionedRestaurant restaurant) {
            return new RestaurantResponse(restaurant.id(), restaurant.slug(), restaurant.name(),
                    restaurant.active(), AdminResponse.from(restaurant.admin()));
        }
    }

    record AdminResponse(UUID id, String email, String displayName, List<String> roles) {

        static AdminResponse from(StaffAccount account) {
            return new AdminResponse(account.id(), account.email(), account.displayName(), account.roles());
        }
    }

    /** What the operator gets back: the account as stored, and never the password. */
    record DemoVisitorResponse(UUID id, String email, String displayName, List<String> roles) {

        static DemoVisitorResponse from(StaffAccount account) {
            return new DemoVisitorResponse(account.id(), account.email(), account.displayName(), account.roles());
        }
    }

    record PaymentCredentialsResponse(
            UUID restaurantId,
            String environment,
            List<String> enabledMethods,
            String webhookEndpointId,
            boolean secretKeyConfigured,
            boolean webhookSecretConfigured,
            int keyVersion,
            Instant updatedAt) {

        static PaymentCredentialsResponse from(PaymentCredentialSummary summary) {
            return new PaymentCredentialsResponse(summary.restaurantId(), summary.environment().name(),
                    summary.enabledMethods(), summary.webhookEndpointId(), true, true, summary.keyVersion(),
                    summary.updatedAt());
        }
    }
}
