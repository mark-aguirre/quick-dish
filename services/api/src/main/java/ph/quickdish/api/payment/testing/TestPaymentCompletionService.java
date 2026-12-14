package ph.quickdish.api.payment.testing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.OrderReleasedEvent;
import ph.quickdish.api.promotion.PromotionReservationService;

/**
 * Completes a fake hosted payment only in deterministic local end-to-end runs.
 *
 * <p>It does the same thing to the order as a real verified payment: the payment becomes paid, the order reaches the
 * kitchen, and the capacity the order's merchant promotions were holding becomes redemptions, all in one
 * transaction. Without that last step a promoted order paid in an end-to-end run would keep a live hold, never
 * appear in its campaign's analytics, and later be closed for payment by the expiry pass.
 */
@Service
@Profile("local-e2e & !prod & !production")
public class TestPaymentCompletionService {
    private final JdbcTemplate jdbc;
    private final byte[] expectedSecret;
    private final ApplicationEventPublisher events;
    private final PromotionReservationService reservations;

    @Autowired
    public TestPaymentCompletionService(JdbcTemplate jdbc,
            @Value("${quickdish.e2e.server-secret:}") String serverSecret,
            ApplicationEventPublisher events, PromotionReservationService reservations) {
        if (serverSecret == null || serverSecret.length() < 24) {
            throw new IllegalStateException("QUICKDISH_E2E_SERVER_SECRET must contain at least 24 characters");
        }
        this.jdbc = jdbc;
        this.expectedSecret = serverSecret.getBytes(StandardCharsets.UTF_8);
        this.events = events;
        this.reservations = reservations;
    }

    public TestPaymentCompletionService(JdbcTemplate jdbc, String serverSecret) {
        this(jdbc, serverSecret, null, null);
    }

    @Transactional
    public Completion complete(String sessionId, String suppliedSecret) {
        requireSecret(suppliedSecret);
        if (sessionId == null || !sessionId.matches("cs_fake_[A-Za-z0-9_]{8,100}")) {
            throw new IllegalArgumentException("Invalid fake payment session");
        }
        Map<String, Object> row = jdbc.queryForMap("""
                select p.id payment_id, p.restaurant_id, p.order_id, o.public_id, o.order_number, o.table_label
                  from payments p join orders o on o.id = p.order_id and o.restaurant_id = p.restaurant_id
                 where p.provider = 'FAKE' and p.provider_session_id = ? for update
                """, sessionId);
        String status = jdbc.queryForObject("select status from payments where id = ?", String.class,
                row.get("payment_id"));
        if ("PAID".equals(status)) {
            return new Completion((UUID) row.get("public_id"), true);
        }
        if (!"PENDING".equals(status)) {
            throw new IllegalStateException("Fake payment is not pending");
        }
        Instant now = Instant.now();
        OffsetDateTime databaseNow = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        // The provider payment id is what a refund is addressed to, so without one every refund of a fake payment
        // would be refused. It is derived from the session, which belongs to exactly one payment row.
        jdbc.update("update payments set status='PAID', paid_at=?, provider_payment_id=?, updated_at=?, "
                        + "version=version+1 where id=?",
                databaseNow, "pay_fake_" + fingerprint(sessionId), databaseNow, row.get("payment_id"));
        jdbc.update("update orders set status='NEW', updated_at=?, version=version+1 where id=? and status='AWAITING_PAYMENT'",
                databaseNow, row.get("order_id"));
        Integer sequence = jdbc.queryForObject(
                "select coalesce(max(sequence),0)+1 from order_status_events where restaurant_id=? and order_id=?",
                Integer.class, row.get("restaurant_id"), row.get("order_id"));
        jdbc.update("insert into order_status_events(id,restaurant_id,order_id,sequence,status,occurred_at) values(?,?,?,?,?,?)",
                UUID.randomUUID(), row.get("restaurant_id"), row.get("order_id"), sequence, "NEW", databaseNow);
        if (reservations != null) {
            // The order is paid, so its merchant promotions are really used, exactly as after a verified webhook.
            reservations.redeem(new TenantId((UUID) row.get("restaurant_id")), (UUID) row.get("order_id"), now);
        }
        if (events != null) {
            Long version = jdbc.queryForObject("select version from orders where id=?", Long.class, row.get("order_id"));
            events.publishEvent(new OrderReleasedEvent(new TenantId((UUID) row.get("restaurant_id")),
                    (UUID) row.get("order_id"), (UUID) row.get("public_id"), String.valueOf(row.get("order_number")),
                    String.valueOf(row.get("table_label")), version == null ? 0 : version, now));
        }
        return new Completion((UUID) row.get("public_id"), false);
    }

    private void requireSecret(String suppliedSecret) {
        byte[] supplied = suppliedSecret == null ? new byte[0] : suppliedSecret.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedSecret, supplied)) {
            throw new SecurityException("Invalid E2E server secret");
        }
    }

    /** pay_fake_&lt;first 12 bytes of sha256(sessionId) in hex&gt;: 24 hex characters, stable, one per session. */
    private static String fingerprint(String sessionId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(sessionId.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required to run the fake payment gateway", e);
        }
    }

    public record Completion(UUID orderPublicId, boolean alreadyCompleted) { }
}
