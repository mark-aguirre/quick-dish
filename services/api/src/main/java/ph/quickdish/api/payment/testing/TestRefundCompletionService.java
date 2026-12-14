package ph.quickdish.api.payment.testing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.payment.FakeRefundLedger;

/**
 * Settles a waiting fake refund only in deterministic local end-to-end runs: the rail that hands the diner a claim
 * link leaves a refund waiting until the diner uses it, and nothing in a local run can play the diner.
 *
 * <p>It does to the refund what a verified refund webhook would: the fake gateway's own answer becomes succeeded,
 * the refund row is settled, and the payment's two counters move with it, all in one transaction. The deferred
 * constraint trigger proves those counters against the refunds behind them when it commits, so this endpoint cannot
 * leave the money in a state a real settlement could not.
 */
@Service
@Profile("local-e2e & !prod & !production")
public class TestRefundCompletionService {

    private final JdbcTemplate jdbc;
    private final byte[] expectedSecret;
    private final FakeRefundLedger refunds;

    @Autowired
    public TestRefundCompletionService(JdbcTemplate jdbc,
            @Value("${quickdish.e2e.server-secret:}") String serverSecret, FakeRefundLedger refunds) {
        if (serverSecret == null || serverSecret.length() < 24) {
            throw new IllegalStateException("QUICKDISH_E2E_SERVER_SECRET must contain at least 24 characters");
        }
        this.jdbc = jdbc;
        this.expectedSecret = serverSecret.getBytes(StandardCharsets.UTF_8);
        this.refunds = refunds;
    }

    public TestRefundCompletionService(JdbcTemplate jdbc, String serverSecret) {
        this(jdbc, serverSecret, null);
    }

    @Transactional
    public Completion complete(String refundId, String suppliedSecret) {
        requireSecret(suppliedSecret);
        UUID id = parse(refundId);
        Map<String, Object> row = jdbc.queryForMap("""
                select restaurant_id, payment_id, amount_centavos, status, provider_refund_id
                  from order_refunds
                 where id = ? and provider = 'FAKE' for update
                """, id);
        String status = String.valueOf(row.get("status"));
        if ("SUCCEEDED".equals(status)) {
            return new Completion(id, true);
        }
        if (!"REQUESTED".equals(status) && !"PENDING".equals(status)) {
            throw new IllegalStateException("Fake refund is not waiting");
        }
        if (refunds != null) {
            // The fake's own answer moves with it, so a later listing of that payment cannot contradict our row.
            refunds.complete((String) row.get("provider_refund_id"));
        }
        OffsetDateTime databaseNow = OffsetDateTime.ofInstant(Instant.now(), ZoneOffset.UTC);
        // The refund row first, then the payment whose counters it moves: the one global lock order.
        jdbc.update("update order_refunds set status='SUCCEEDED', settled_at=?, updated_at=?, "
                        + "lease_expires_at=null, next_attempt_at=null where restaurant_id=? and id=?",
                databaseNow, databaseNow, row.get("restaurant_id"), id);
        long amount = ((Number) row.get("amount_centavos")).longValue();
        jdbc.update("update payments set refunded_centavos=refunded_centavos+?, "
                        + "refund_pending_centavos=refund_pending_centavos-?, updated_at=? "
                        + "where restaurant_id=? and id=?",
                amount, amount, databaseNow, row.get("restaurant_id"), row.get("payment_id"));
        return new Completion(id, false);
    }

    private static UUID parse(String refundId) {
        try {
            return UUID.fromString(refundId);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new IllegalArgumentException("Invalid fake refund");
        }
    }

    private void requireSecret(String suppliedSecret) {
        byte[] supplied = suppliedSecret == null ? new byte[0] : suppliedSecret.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedSecret, supplied)) {
            throw new SecurityException("Invalid E2E server secret");
        }
    }

    public record Completion(UUID refundId, boolean alreadyCompleted) { }
}
