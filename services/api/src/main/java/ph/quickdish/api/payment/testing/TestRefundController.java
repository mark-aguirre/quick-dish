package ph.quickdish.api.payment.testing;

import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Keyed local-only endpoint that settles a waiting fake refund the way a verified webhook would. */
@RestController
@RequestMapping("/api/test/v1/refunds")
@Profile("local-e2e & !prod & !production")
public final class TestRefundController {
    private final TestRefundCompletionService refunds;

    public TestRefundController(TestRefundCompletionService refunds) {
        this.refunds = refunds;
    }

    @PostMapping("/{refundId}/complete")
    ResponseEntity<Map<String, Object>> complete(@PathVariable String refundId,
            @RequestHeader("X-E2E-Secret") String secret) {
        TestRefundCompletionService.Completion completed = refunds.complete(refundId, secret);
        return ResponseEntity.ok(Map.of("refundId", completed.refundId(),
                "alreadyCompleted", completed.alreadyCompleted()));
    }
}
