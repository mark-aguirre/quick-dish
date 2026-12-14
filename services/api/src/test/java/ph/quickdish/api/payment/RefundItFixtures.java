package ph.quickdish.api.payment;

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

/**
 * Seeds the rows a refund needs, the way checkout and the payment worker leave them: an order with its items, the
 * {@code CHARGE} calculation snapshot it was charged under (both pointers at it, as a paid order has), its status
 * timeline, and a {@code PAID} payment carrying a provider payment id.
 *
 * <p>It writes the database directly rather than driving checkout, so a refund test can state the order it is
 * about in one line and vary one thing at a time.
 */
final class RefundItFixtures {

    static final String CALCULATION_VERSION = "QUICKDISH_CALCULATION_3.0";
    static final String POLICY_VERSION = "PH_STATUTORY_DISCOUNT_1.0";
    static final String PROMOTION_POLICY_VERSION = "QUICKDISH_PROMOTION_1.0";

    private RefundItFixtures() {
    }

    /** One seeded order: its ids, its order number, its version and the lines it sold. */
    record SeededOrder(UUID restaurantId, UUID orderId, UUID publicId, String orderNumber, long version,
            long payableCentavos, UUID snapshotId, UUID paymentId, String providerPaymentId, String token,
            List<SeededLine> lines) {

        UUID line(int position) {
            return lines.get(position).orderItemId();
        }
    }

    /** One sold line of a seeded order. */
    record SeededLine(UUID orderItemId, String name, int quantity, long lineTotalCentavos) {
    }

    /**
     * One line to seed: a product name, the units sold, the catalog gross of all of them and the unit price the
     * catalog carries. The two amounts are separate because {@code products_price_valid} caps a single price at
     * 10^8 centavos while an order total has no such ceiling, so a line above the arithmetic guard needs both.
     */
    record Line(String name, int quantity, long lineTotalCentavos, long unitPriceCentavos) {

        Line(String name, int quantity, long lineTotalCentavos) {
            this(name, quantity, lineTotalCentavos, lineTotalCentavos / quantity);
        }
    }

    /**
     * What an order was charged, for the one case a test needs to state it rather than derive it from the lines:
     * an order whose charged gross is above the arithmetic guard while its payable is not, which the service
     * refuses before it computes anything and therefore before it would notice that the lines do not agree.
     */
    record Charged(long merchantDiscountCentavos, long payableCentavos) {
    }

    static UUID restaurant(JdbcTemplate jdbc, String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, slug);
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

    /** A paid order with no claim and no promotion: the plain case every refusal test starts from. */
    static SeededOrder paidOrder(JdbcTemplate jdbc, UUID restaurantId, UUID tableId, int sequence, Instant at,
            List<Line> lines) {
        return order(jdbc, restaurantId, tableId, sequence, at, lines, "NEW", "PAID", "gcash", true);
    }



    /**
     * An order of this restaurant, with the payment the status implies.
     *
     * @param paymentStatus the payment row's status, or null for an order with no payment row at all
     * @param withProviderPaymentId false for a paid payment the provider never named, which cannot be refunded
     */
    static SeededOrder order(JdbcTemplate jdbc, UUID restaurantId, UUID tableId, int sequence, Instant at,
            List<Line> lines, String orderStatus, String paymentStatus, String method,
            boolean withProviderPaymentId) {
        return order(jdbc, restaurantId, tableId, sequence, at, lines, orderStatus, paymentStatus, method,
                withProviderPaymentId, null);
    }

    static SeededOrder order(JdbcTemplate jdbc, UUID restaurantId, UUID tableId, int sequence, Instant at,
            List<Line> lines, String orderStatus, String paymentStatus, String method,
            boolean withProviderPaymentId, Charged charged) {
        UUID orderId = UUID.randomUUID();
        UUID publicId = UUID.randomUUID();
        LocalDate date = at.atZone(ZoneId.of("Asia/Manila")).toLocalDate();
        String number = "%tY%<tm%<td-%04d".formatted(date, sequence);
        String token = UUID.randomUUID().toString().replace("-", "") + "abcdefghijk";
        long gross = lines.stream().mapToLong(Line::lineTotalCentavos).sum();
        UUID chairId = jdbc.queryForObject(
                "select id from dining_chairs where table_id = ? order by display_order limit 1", UUID.class,
                tableId);
        List<String> path = switch (orderStatus) {
            case "AWAITING_PAYMENT" -> List.of("AWAITING_PAYMENT");
            case "COMPLETED" -> List.of("AWAITING_PAYMENT", "NEW", "PREPARING", "COMPLETED");
            case "CANCELLED" -> List.of("AWAITING_PAYMENT", "NEW", "CANCELLED");
            default -> List.of("AWAITING_PAYMENT", "NEW");
        };
        long version = path.size() - 1;
        jdbc.update("insert into orders (id, restaurant_id, public_id, table_id, table_label, chair_id, chair_label, "
                + "restaurant_name, order_number, order_date, status, version, total_centavos, client_request_id, "
                + "request_fingerprint, access_token_hash, access_token_key_version, access_token_nonce, "
                + "access_token_ciphertext, created_at, updated_at) values (?, ?, ?, ?, 'Table 7', ?, 'Chair 01', "
                + "'Casa', ?, ?, ?, ?, ?, ?, ?, ?, 1, decode('000000000000000000000000', 'hex'), ?, ?, ?)",
                orderId, restaurantId, publicId, tableId, chairId, number, date, orderStatus, version, gross,
                UUID.randomUUID(), new byte[32], sha256(token.getBytes(StandardCharsets.US_ASCII)), new byte[59],
                Timestamp.from(at), Timestamp.from(at));
        for (int index = 0; index < path.size(); index++) {
            jdbc.update("insert into order_status_events (id, restaurant_id, order_id, sequence, status, "
                    + "occurred_at) values (?, ?, ?, ?, ?, ?)", UUID.randomUUID(), restaurantId, orderId,
                    index + 1, path.get(index), Timestamp.from(at.plusSeconds(60L * index)));
        }

        UUID category = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", category, restaurantId, "Mains " + category);
        List<SeededLine> seeded = new ArrayList<>(lines.size());
        for (int position = 0; position < lines.size(); position++) {
            Line line = lines.get(position);
            UUID product = UUID.randomUUID();
            long unit = line.unitPriceCentavos();
            jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                    + "display_position, available) values (?, ?, ?, ?, ?, ?, true)", product, restaurantId,
                    category, line.name() + " " + product, unit, position);
            UUID itemId = UUID.randomUUID();
            jdbc.update("insert into order_items (id, restaurant_id, order_id, position, product_id, product_name, "
                    + "unit_price_centavos, quantity, note, line_total_centavos) values (?, ?, ?, ?, ?, ?, ?, ?, "
                    + "null, ?)", itemId, restaurantId, orderId, position, product, line.name(), unit,
                    line.quantity(), line.lineTotalCentavos());
            seeded.add(new SeededLine(itemId, line.name(), line.quantity(), line.lineTotalCentavos()));
        }

        // What the order was charged is the catalog gross unless the test states otherwise.
        long merchantDiscount = charged == null ? 0 : charged.merchantDiscountCentavos();
        long payable = charged == null ? gross : charged.payableCentavos();
        UUID snapshotId = chargeSnapshot(jdbc, restaurantId, orderId, gross, merchantDiscount, payable, at);
        UUID paymentId = null;
        String providerPaymentId = null;
        if (paymentStatus != null) {
            providerPaymentId = withProviderPaymentId
                    ? "pay_" + UUID.randomUUID().toString().replace("-", "") : null;
            paymentId = payment(jdbc, restaurantId, orderId, paymentStatus, payable, method, providerPaymentId, at);
        }
        return new SeededOrder(restaurantId, orderId, publicId, number, version, payable, snapshotId, paymentId,
                providerPaymentId, token, List.copyOf(seeded));
    }

    /** The snapshot an order was charged under, with both of the order's pointers moved to it. */
    static UUID chargeSnapshot(JdbcTemplate jdbc, UUID restaurantId, UUID orderId, long gross,
            long merchantDiscount, long payable, Instant at) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into calculation_snapshots (id, restaurant_id, order_id, calculation_version, "
                + "policy_version, promotion_policy_version, provisional, kind, gross_centavos, "
                + "merchant_discount_centavos, eligible_gross_centavos, eligible_base_centavos, "
                + "vat_exempt_centavos, discount_centavos, non_eligible_centavos, payable_centavos, created_at) "
                + "values (?, ?, ?, ?, ?, ?, false, 'CHARGE', ?, ?, 0, 0, 0, 0, ?, ?, ?)",
                id, restaurantId, orderId, CALCULATION_VERSION, POLICY_VERSION,
                // A non-zero merchant discount has to name the policy that granted it.
                merchantDiscount > 0 ? PROMOTION_POLICY_VERSION : null,
                gross, merchantDiscount, gross - merchantDiscount, payable, Timestamp.from(at));
        // A paid order's two pointers are equal and its calculation is frozen, which the orders table requires.
        jdbc.update("update orders set current_calculation_snapshot_id = ?, frozen_calculation_snapshot_id = ?, "
                + "calculation_frozen_at = ?, total_centavos = ? where id = ?", id, id, Timestamp.from(at),
                payable, orderId);
        return id;
    }

    static UUID payment(JdbcTemplate jdbc, UUID restaurantId, UUID orderId, String status, long amount,
            String method, String providerPaymentId, Instant at) {
        UUID id = UUID.randomUUID();
        String session = "cs_" + UUID.randomUUID().toString().replace("-", "");
        boolean paid = "PAID".equals(status);
        jdbc.update("insert into payments (id, restaurant_id, order_id, provider, environment, status, "
                + "amount_centavos, provider_session_id, checkout_url, attempt_count, provider_payment_id, "
                + "payment_method, paid_at, created_at, updated_at) values (?, ?, ?, 'FAKE', 'TEST', ?, ?, ?, ?, 1, "
                + "?, ?, ?, ?, ?)", id, restaurantId, orderId, status, amount, session,
                "http://localhost:4173/fake-checkout/" + session, providerPaymentId, paid ? method : null,
                paid ? Timestamp.from(at.plusSeconds(30)) : null, Timestamp.from(at), Timestamp.from(at));
        return id;
    }

    /** Moves a paid payment's {@code paid_at} back, which is how a window refusal is set up. */
    static void paidAt(JdbcTemplate jdbc, UUID paymentId, Instant at) {
        jdbc.update("update payments set paid_at = ? where id = ?", Timestamp.from(at), paymentId);
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
