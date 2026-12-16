package ph.quickdish.api.reports;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Seeds the rows a report reads, the way checkout and the payment worker leave them: an order with its lines and
 * their category, the frozen {@code CHARGE} snapshot it was charged under, its status timeline, a payment, and
 * optionally a statutory claim or a refund.
 *
 * <p>It writes the database directly rather than driving checkout, so a reporting test can state the sales it is
 * about in a few lines and vary one thing at a time: the day, the method, the claim, the refund, the status that
 * must keep an order out of the numbers.
 */
final class ReportItFixtures {

    static final String CALCULATION_VERSION = "QUICKDISH_CALCULATION_3.0";
    static final String POLICY_VERSION = "PH_STATUTORY_DISCOUNT_1.0";
    static final String PROMOTION_POLICY_VERSION = "PH_MERCHANT_PROMOTION_1.0";
    private static final ZoneId MANILA = ZoneId.of("Asia/Manila");

    private ReportItFixtures() {
    }

    /**
     * One line to seed: the name, the units sold and the catalog gross of all of them.
     *
     * <p>A line carries no promotion discount of its own. A database trigger proves every line's
     * {@code merchant_discount_centavos} against its {@code order_promotion_adjustments} rows, so putting one here
     * would mean seeding a whole promotion revision to describe a discount the reports read off the snapshot
     * anyway. {@link Charged#promoted} is how a promoted sale is stated instead.
     */
    record Line(String name, int quantity, long lineTotalCentavos, boolean eligible) {

        static Line plain(String name, int quantity, long lineTotalCentavos) {
            return new Line(name, quantity, lineTotalCentavos, false);
        }

        static Line eligible(String name, int quantity, long lineTotalCentavos) {
            return new Line(name, quantity, lineTotalCentavos, true);
        }
    }

    /** What the order was charged, as the frozen snapshot records it. */
    record Charged(long merchantDiscountCentavos, long eligibleGrossCentavos, long eligibleBaseCentavos,
            long vatExemptCentavos, long statutoryDiscountCentavos, long payableCentavos) {

        static Charged plain(long gross) {
            return new Charged(0, 0, 0, 0, 0, gross);
        }

        static Charged promoted(long gross, long merchantDiscount) {
            return new Charged(merchantDiscount, 0, 0, 0, 0, gross - merchantDiscount);
        }
    }

    record SeededOrder(UUID restaurantId, UUID orderId, String orderNumber, UUID snapshotId, UUID paymentId,
            long payableCentavos, long grossCentavos) {
    }

    static UUID restaurant(JdbcTemplate jdbc, String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug,
                "Casa Verde");
        return id;
    }

    static UUID table(JdbcTemplate jdbc, UUID restaurantId, String label) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, scene_token_key_version, "
                + "scene_token_nonce, scene_token_ciphertext) values (?, ?, ?, sha256(gen_random_uuid()::text::bytea),"
                + " 1, decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", id, restaurantId, label);
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, ordering_enabled, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext, "
                + "scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, sha256(gen_random_uuid()::text::bytea),"
                + " 1, decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                UUID.randomUUID(), restaurantId, id);
        return id;
    }

    static UUID category(JdbcTemplate jdbc, UUID restaurantId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", id, restaurantId, name);
        return id;
    }

    /** A confirmed sale: a paid payment, its order, its lines and the frozen calculation it was charged under. */
    static SeededOrder paidOrder(JdbcTemplate jdbc, UUID restaurantId, UUID tableId, UUID categoryId, int sequence,
            Instant paidAt, String method, List<Line> lines, Charged charged) {
        return order(jdbc, restaurantId, tableId, categoryId, sequence, paidAt, lines, charged, "NEW", "PAID",
                method, null);
    }

    /**
     * An order of this restaurant with the payment its status implies.
     *
     * @param paymentStatus the payment row's status, or null for an order with no payment row at all
     * @param claimType {@code SENIOR_CITIZEN}, {@code PWD}, or null for an order with no claim
     */
    static SeededOrder order(JdbcTemplate jdbc, UUID restaurantId, UUID tableId, UUID categoryId, int sequence,
            Instant at, List<Line> lines, Charged charged, String orderStatus, String paymentStatus, String method,
            String claimType) {
        UUID orderId = UUID.randomUUID();
        LocalDate date = at.atZone(MANILA).toLocalDate();
        String number = "%tY%<tm%<td-%04d".formatted(date, sequence);
        String token = UUID.randomUUID().toString().replace("-", "") + "abcdefghijk";
        long gross = gross(lines);
        UUID chairId = jdbc.queryForObject(
                "select id from dining_chairs where table_id = ? order by display_order limit 1", UUID.class,
                tableId);
        List<String> path = switch (orderStatus) {
            case "AWAITING_PAYMENT" -> List.of("AWAITING_PAYMENT");
            case "CANCELLED" -> List.of("AWAITING_PAYMENT", "CANCELLED");
            default -> List.of("AWAITING_PAYMENT", "NEW");
        };
        jdbc.update("insert into orders (id, restaurant_id, public_id, table_id, table_label, chair_id, chair_label, "
                + "restaurant_name, order_number, order_date, status, version, total_centavos, client_request_id, "
                + "request_fingerprint, access_token_hash, access_token_key_version, access_token_nonce, "
                + "access_token_ciphertext, created_at, updated_at) values (?, ?, ?, ?, 'Table 7', ?, 'Chair 01', "
                + "'Casa Verde', ?, ?, ?, ?, ?, ?, ?, ?, 1, decode('000000000000000000000000', 'hex'), ?, ?, ?)",
                orderId, restaurantId, UUID.randomUUID(), tableId, chairId, number, date, orderStatus,
                path.size() - 1, charged.payableCentavos(), UUID.randomUUID(), new byte[32],
                sha256(token.getBytes(StandardCharsets.US_ASCII)), new byte[59], Timestamp.from(at),
                Timestamp.from(at));
        for (int index = 0; index < path.size(); index++) {
            jdbc.update("insert into order_status_events (id, restaurant_id, order_id, sequence, status, "
                    + "occurred_at) values (?, ?, ?, ?, ?, ?)", UUID.randomUUID(), restaurantId, orderId,
                    index + 1, path.get(index), Timestamp.from(at.plusSeconds(60L * index)));
        }
        for (int position = 0; position < lines.size(); position++) {
            Line line = lines.get(position);
            UUID product = UUID.randomUUID();
            long unit = line.lineTotalCentavos() / line.quantity();
            jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                    + "display_position, available, tax_treatment, statutory_discount_eligible) "
                    + "values (?, ?, ?, ?, ?, ?, true, 'VATABLE', ?)", product, restaurantId, categoryId,
                    line.name() + " " + product, unit, position, line.eligible());
            jdbc.update("insert into order_items (id, restaurant_id, order_id, position, product_id, product_name, "
                    + "unit_price_centavos, quantity, note, line_total_centavos, tax_treatment, "
                    + "statutory_discount_eligible, merchant_discount_centavos) "
                    + "values (?, ?, ?, ?, ?, ?, ?, ?, null, ?, 'VATABLE', ?, ?)",
                    UUID.randomUUID(), restaurantId, orderId, position, product, line.name(), unit,
                    line.quantity(), line.lineTotalCentavos(), line.eligible(), 0);
        }
        UUID claimId = claimType == null ? null : claim(jdbc, restaurantId, orderId, claimType, at);
        UUID snapshotId = chargeSnapshot(jdbc, restaurantId, orderId, gross, charged, claimId, claimType, at);
        UUID paymentId = paymentStatus == null ? null
                : payment(jdbc, restaurantId, orderId, paymentStatus, charged.payableCentavos(), method, at);
        return new SeededOrder(restaurantId, orderId, number, snapshotId, paymentId, charged.payableCentavos(),
                gross);
    }

    private static UUID chargeSnapshot(JdbcTemplate jdbc, UUID restaurantId, UUID orderId, long gross,
            Charged charged, UUID claimId, String claimType, Instant at) {
        UUID id = UUID.randomUUID();
        long postPromotion = gross - charged.merchantDiscountCentavos();
        jdbc.update("insert into calculation_snapshots (id, restaurant_id, order_id, calculation_version, "
                + "policy_version, provisional, kind, gross_centavos, merchant_discount_centavos, "
                + "eligible_gross_centavos, eligible_base_centavos, vat_exempt_centavos, discount_centavos, "
                + "non_eligible_centavos, payable_centavos, vat_registration, claim_id, claim_type, "
                + "claim_status, promotion_policy_version, created_at) "
                + "values (?, ?, ?, ?, ?, false, 'CHARGE', ?, ?, ?, ?, ?, ?, ?, ?, 'VAT_REGISTERED', ?, ?, ?, ?, ?)",
                id, restaurantId, orderId, CALCULATION_VERSION, POLICY_VERSION, gross,
                charged.merchantDiscountCentavos(), charged.eligibleGrossCentavos(),
                charged.eligibleBaseCentavos(), charged.vatExemptCentavos(),
                charged.statutoryDiscountCentavos(), postPromotion - charged.eligibleGrossCentavos(),
                charged.payableCentavos(), claimId, claimType, claimId == null ? null : "VERIFIED",
                charged.merchantDiscountCentavos() == 0 ? null : PROMOTION_POLICY_VERSION, Timestamp.from(at));
        jdbc.update("update orders set current_calculation_snapshot_id = ?, frozen_calculation_snapshot_id = ?, "
                + "calculation_frozen_at = ?, total_centavos = ? where id = ?", id, id, Timestamp.from(at),
                charged.payableCentavos(), orderId);
        return id;
    }

    static UUID payment(JdbcTemplate jdbc, UUID restaurantId, UUID orderId, String status, long amount,
            String method, Instant at) {
        UUID id = UUID.randomUUID();
        String session = "cs_" + UUID.randomUUID().toString().replace("-", "");
        boolean paid = "PAID".equals(status);
        jdbc.update("insert into payments (id, restaurant_id, order_id, provider, environment, status, "
                + "amount_centavos, provider_session_id, checkout_url, attempt_count, provider_payment_id, "
                + "payment_method, paid_at, created_at, updated_at) values (?, ?, ?, 'FAKE', 'TEST', ?, ?, ?, ?, 1, "
                + "?, ?, ?, ?, ?)", id, restaurantId, orderId, status, amount, session,
                "http://localhost:4173/fake-checkout/" + session,
                "pay_" + UUID.randomUUID().toString().replace("-", ""), paid ? method : null,
                paid ? Timestamp.from(at) : null, Timestamp.from(at), Timestamp.from(at));
        return id;
    }

    /**
     * A verified claim of this order. The evidence is filler bytes of the right shape: no report reads it, and
     * nothing in this feature can decrypt it.
     */
    private static UUID claim(JdbcTemplate jdbc, UUID restaurantId, UUID orderId, String claimType, Instant at) {
        UUID claimId = UUID.randomUUID();
        jdbc.update("""
                insert into statutory_claims (id, restaurant_id, order_id, claim_type, status, version,
                    customer_preference, id_type, id_reference_masked, customer_name_key_version,
                    customer_name_nonce, customer_name_ciphertext, id_reference_key_version,
                    id_reference_nonce, id_reference_ciphertext, submitted_at, decided_at, decided_by)
                values (?, ?, ?, ?, 'VERIFIED', 0, 'BEST', 'SENIOR_CITIZEN_ID', '****1234', 1, ?, ?, 1, ?, ?, ?,
                    ?, ?)
                """, claimId, restaurantId, orderId, claimType, new byte[12], new byte[32], new byte[12],
                new byte[32], Timestamp.from(at), Timestamp.from(at), staffId(jdbc, restaurantId));
        return claimId;
    }

    /** One refund of this order, as the refund service leaves it, with its payment counters in the same commit. */
    static void refund(JdbcTemplate jdbc, TransactionTemplate transactions, SeededOrder order, UUID actorId,
            String status, long amount, Instant requestedAt, Instant settledAt) {
        transactions.execute(ignored -> {
            UUID refundId = UUID.randomUUID();
            UUID remainder = UUID.randomUUID();
            jdbc.update("insert into calculation_snapshots (id, restaurant_id, order_id, calculation_version, "
                    + "policy_version, provisional, kind, gross_centavos, merchant_discount_centavos, "
                    + "eligible_gross_centavos, eligible_base_centavos, vat_exempt_centavos, discount_centavos, "
                    + "non_eligible_centavos, payable_centavos, created_at) "
                    + "values (?, ?, ?, ?, ?, false, 'REFUND_REMAINDER', 0, 0, 0, 0, 0, 0, 0, 0, ?)",
                    remainder, order.restaurantId(), order.orderId(), CALCULATION_VERSION, POLICY_VERSION,
                    Timestamp.from(requestedAt));
            boolean settled = "SUCCEEDED".equals(status) || "FAILED".equals(status);
            jdbc.update("""
                    insert into order_refunds (id, restaurant_id, order_id, payment_id, resulting_snapshot_id, kind,
                        status, amount_centavos, gross_centavos, merchant_discount_centavos, vat_exempt_centavos,
                        statutory_discount_centavos, reason_code, actor_id, client_request_id, provider,
                        environment, provider_refund_id, provider_reason, failure_code, requested_at, settled_at,
                        created_at, updated_at)
                    values (?, ?, ?, ?, ?, 'AMOUNT', ?, ?, ?, 0, 0, 0, 'WRONG_ORDER', ?, ?, 'FAKE', 'TEST', ?,
                        'requested_by_customer', ?, ?, ?, ?, ?)
                    """, refundId, order.restaurantId(), order.orderId(), order.paymentId(), remainder, status,
                    amount, amount, actorId, UUID.randomUUID(),
                    "rf_" + UUID.randomUUID().toString().replace("-", ""),
                    "FAILED".equals(status) ? "PROVIDER_REFUSED" : null, Timestamp.from(requestedAt),
                    settled ? Timestamp.from(settledAt) : null, Timestamp.from(requestedAt),
                    Timestamp.from(requestedAt));
            if ("SUCCEEDED".equals(status)) {
                jdbc.update("update payments set refunded_centavos = refunded_centavos + ? where id = ?", amount,
                        order.paymentId());
            } else if (!"FAILED".equals(status)) {
                jdbc.update("update payments set refund_pending_centavos = refund_pending_centavos + ? "
                        + "where id = ?", amount, order.paymentId());
            }
            return refundId;
        });
    }

    static UUID staffId(JdbcTemplate jdbc, UUID restaurantId) {
        return jdbc.queryForObject("select id from staff_users where restaurant_id = ? order by created_at limit 1",
                UUID.class, restaurantId);
    }

    static long gross(List<Line> lines) {
        return lines.stream().mapToLong(Line::lineTotalCentavos).sum();
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
