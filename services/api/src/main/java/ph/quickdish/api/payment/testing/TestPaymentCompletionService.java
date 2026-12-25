package ph.quickdish.api.payment.testing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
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
import ph.quickdish.api.payment.SettlementLedger;
import ph.quickdish.api.promotion.PromotionReservationService;
import ph.quickdish.api.tab.TabPaymentRelease;
import ph.quickdish.api.tab.TabQuery;
import ph.quickdish.api.tab.TabShareFacts;

/**
 * Completes a fake hosted payment only in deterministic local end-to-end runs.
 *
 * <p>It does the same thing to the order as a real verified payment: the tender is allocated against the bill, the
 * payment becomes paid, the order reaches the kitchen once the allocations cover what is owed, and the capacity the
 * order's merchant promotions were holding becomes redemptions, all in one
 * transaction. Without that last step a promoted order paid in an end-to-end run would keep a live hold, never
 * appear in its campaign's analytics, and later be closed for payment by the expiry pass.
 *
 * <p>A payment made against one share of a table's tab carries no order at all, so it settles the way a verified
 * webhook settles one: the share is marked paid and the tab closes when its shares sum to the bill, through the
 * tab feature's own release. Its round is already on the board and its promotion holds were already redeemed when
 * the food was placed, so neither happens again here.
 */
@Service
@Profile("local-e2e & !prod & !production")
public class TestPaymentCompletionService {
    private final JdbcTemplate jdbc;
    private final byte[] expectedSecret;
    private final ApplicationEventPublisher events;
    private final PromotionReservationService reservations;
    private final TabQuery tabs;
    private final TabPaymentRelease tabRelease;
    private final SettlementLedger ledger;

    @Autowired
    public TestPaymentCompletionService(JdbcTemplate jdbc,
            @Value("${quickdish.e2e.server-secret:}") String serverSecret,
            ApplicationEventPublisher events, PromotionReservationService reservations,
            TabQuery tabs, TabPaymentRelease tabRelease, SettlementLedger ledger) {
        if (serverSecret == null || serverSecret.length() < 24) {
            throw new IllegalStateException("QUICKDISH_E2E_SERVER_SECRET must contain at least 24 characters");
        }
        this.jdbc = jdbc;
        this.expectedSecret = serverSecret.getBytes(StandardCharsets.UTF_8);
        this.events = events;
        this.reservations = reservations;
        this.tabs = tabs;
        this.tabRelease = tabRelease;
        this.ledger = ledger;
    }

    public TestPaymentCompletionService(JdbcTemplate jdbc, String serverSecret) {
        this(jdbc, serverSecret, null, null, null, null, null);
    }

    @Transactional
    public Completion complete(String sessionId, String suppliedSecret) {
        requireSecret(suppliedSecret);
        if (sessionId == null || !sessionId.matches("cs_fake_[A-Za-z0-9_]{8,100}")) {
            throw new IllegalArgumentException("Invalid fake payment session");
        }
        // A share payment has no order, so the order side is joined as an outer one and only the payment row is
        // locked: `for update` may not be applied to the nullable side of an outer join.
        Map<String, Object> row = jdbc.queryForMap("""
                select p.id payment_id, p.restaurant_id, p.order_id, p.tab_share_id, p.amount_centavos,
                       o.public_id, o.order_number, o.table_label
                  from payments p left join orders o on o.id = p.order_id and o.restaurant_id = p.restaurant_id
                 where p.provider = 'FAKE' and p.provider_session_id = ? for update of p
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
        // What this tender settles of the bill, recorded before anything is released, exactly as the webhook
        // settler does it. Without this the bill's ledger row stays open at zero and the sale, though paid, is
        // never a settled one: no receipt is issued for it and the counter is still owed the whole amount.
        TenantId tenant = new TenantId((UUID) row.get("restaurant_id"));
        boolean settled = allocate(tenant, (UUID) row.get("order_id"), (UUID) row.get("tab_share_id"),
                ((Number) row.get("amount_centavos")).longValue(), now);
        if (row.get("order_id") == null) {
            if (settled) {
                settleShare(tenant, (UUID) row.get("tab_share_id"),
                        ((Number) row.get("amount_centavos")).longValue());
            }
            return new Completion(null, false);
        }
        if (!settled) {
            // Money arrived for part of a bill: the payment is paid and the order stays where it is, because only
            // the allocations reaching the amount due release anything.
            return new Completion((UUID) row.get("public_id"), false);
        }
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

    /**
     * Records this tender against its bill and says whether that settles it, which is what decides whether
     * anything is released. A bill with no ledger row predates the ledger, and for it this payment is the whole
     * bill, exactly as it was before mixed tender existed.
     *
     * @throws IllegalStateException when the tender is more than the bill still owes, which no fake checkout this
     *         product opens can be, so it is a broken fixture rather than something to record and carry on from
     */
    private boolean allocate(TenantId tenant, UUID orderId, UUID shareId, long amountCentavos, Instant now) {
        if (ledger == null) {
            return true;
        }
        Optional<SettlementLedger.Balance> bill = orderId != null
                ? ledger.lockIfPresentForOrder(tenant, orderId)
                : ledger.lockIfPresentForShare(tenant, shareId);
        if (bill.isEmpty()) {
            return true;
        }
        return ledger.tryAddAllocation(tenant, bill.get().settlementId(), amountCentavos, now)
                .map(SettlementLedger.Balance::settled)
                .orElseThrow(() -> new IllegalStateException(
                        "A fake payment is more than its bill still owes"));
    }

    /**
     * Settles one share of a tab, through the tab feature's own release and in this transaction, so the payment,
     * the share and the tab commit together exactly as they do for a verified webhook.
     */
    private void settleShare(TenantId tenant, UUID shareId, long paidCentavos) {
        if (tabs == null || tabRelease == null) {
            throw new IllegalStateException("A tab share cannot be settled without the tab feature");
        }
        TabShareFacts share = tabs.findShare(tenant, shareId)
                .orElseThrow(() -> new IllegalStateException("The share a fake payment was made for is gone"));
        TabPaymentRelease.Result result = tabRelease.release(tenant, shareId, share.paymentReference(),
                paidCentavos);
        if (result != TabPaymentRelease.Result.RELEASED && result != TabPaymentRelease.Result.ALREADY_PAID) {
            throw new IllegalStateException("A fake share payment was refused: " + result);
        }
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

    /** {@code orderPublicId} is null for a payment made against a share of a tab, which has no order. */
    public record Completion(UUID orderPublicId, boolean alreadyCompleted) { }
}
