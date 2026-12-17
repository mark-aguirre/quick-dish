package ph.quickdish.api.payment.testing;

import java.util.HashMap;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Keyed local-only endpoint used by the fake hosted checkout page. */
@RestController
@RequestMapping("/api/test/v1/payments")
@Profile("local-e2e & !prod & !production")
public final class TestPaymentController {
    private final TestPaymentCompletionService payments;

    public TestPaymentController(TestPaymentCompletionService payments) {
        this.payments = payments;
    }

    @PostMapping("/{sessionId}/complete")
    ResponseEntity<Map<String, Object>> complete(@PathVariable String sessionId,
            @RequestHeader("X-E2E-Secret") String secret) {
        TestPaymentCompletionService.Completion completed = payments.complete(sessionId, secret);
        // A share of a tab has no order, so the order id is reported as null rather than left out.
        Map<String, Object> body = new HashMap<>();
        body.put("orderPublicId", completed.orderPublicId());
        body.put("alreadyCompleted", completed.alreadyCompleted());
        return ResponseEntity.ok(body);
    }
}
