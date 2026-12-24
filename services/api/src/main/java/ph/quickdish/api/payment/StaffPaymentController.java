package ph.quickdish.api.payment;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.payment.PaymentAttentionViews.AttentionOutcome;
import ph.quickdish.api.payment.PaymentAttentionViews.AttentionPage;
import ph.quickdish.api.payment.StaffPaymentViews.PaymentPage;

/**
 * The staff payment list for restaurant administrators. Transport only: the restaurant comes from the access token
 * through {@link StaffPaymentService}, never from a parameter. Filters are the provider {@code status}, staff-facing
 * outcome {@code group}, free-text {@code query}, and {@code from}/{@code to} ISO dates. Responses are never cached.
 */
@RestController
@RequestMapping("/api/staff/v1/payments")
@PreAuthorize("hasAuthority('PERM_PAYMENT_READ')")
class StaffPaymentController {

    private final StaffPaymentService payments;
    private final PaymentAttentionService attention;

    StaffPaymentController(StaffPaymentService payments, PaymentAttentionService attention) {
        this.payments = payments;
        this.attention = attention;
    }

    @GetMapping
    ResponseEntity<PaymentPage> list(
            @RequestParam(required = false) PaymentStatus status,
            @RequestParam(required = false) PaymentStatusGroup group,
            @RequestParam(required = false) @Size(max = 100) String query,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "" + StaffPaymentService.DEFAULT_PAGE_SIZE) @Min(1)
            @Max(StaffPaymentService.MAX_PAGE_SIZE) int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(payments.list(status, group, from, to, query, page, size));
    }

    /** The queue the counter works when a customer says it did not go through. */
    @GetMapping("/attention")
    ResponseEntity<AttentionPage> attention(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "" + PaymentAttentionService.DEFAULT_PAGE_SIZE) @Min(1)
            @Max(PaymentAttentionService.MAX_PAGE_SIZE) int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(attention.list(page, size));
    }

    /**
     * One of the three safe acts on a stuck payment. Each delegates to the shipped path for that act, which is
     * what decides whether it is allowed; there is no act here that moves money this product has not verified.
     */
    @PostMapping(path = "/{paymentId}/attention-action", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<AttentionOutcome> actOnAttention(@PathVariable UUID paymentId,
            @RequestBody PaymentAttentionRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(attention.act(paymentId, request));
    }
}
