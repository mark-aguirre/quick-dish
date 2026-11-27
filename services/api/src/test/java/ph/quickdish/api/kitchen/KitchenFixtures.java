package ph.quickdish.api.kitchen;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Seeds restaurants, tables, orders (with items, a modifier, a note and a status timeline) and payments straight into
 * the database, the way checkout and the payment worker leave them, so the staff-side tests start from known state.
 */
public final class KitchenFixtures {

    /** The kitchen's life of an order, in order. */
    private static final List<String> CHAIN =
            List.of("AWAITING_PAYMENT", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED");

    private KitchenFixtures() {
    }

    /** One seeded order. */
    public record Seeded(UUID restaurantId, UUID orderId, UUID publicId, String orderNumber, String token,
            long version) {
    }

    public static UUID restaurant(JdbcTemplate jdbc, String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, slug);
        return id;
    }

    public static UUID table(JdbcTemplate jdbc, UUID restaurantId, String label) {
        UUID id = UUID.randomUUID();
        byte[] hash = sha256(UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII));
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, scene_token_key_version, "
                + "scene_token_nonce, scene_token_ciphertext) values (?, ?, ?, ?, 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", id, restaurantId, label, hash);
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, ordering_enabled, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext, "
                + "scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, sha256(gen_random_uuid()::text::bytea), "
                + "1, decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                UUID.randomUUID(), restaurantId, id);
        return id;
    }

    /**
     * An order in {@code status}. Its timeline holds one entry per status it has been through, one minute apart,
     * the first at {@code createdAt}; its version equals the number of changes after the first. A
     * {@code PAYMENT_FAILED} order has the timeline AWAITING_PAYMENT, PAYMENT_FAILED.
     */
    public static Seeded order(JdbcTemplate jdbc, UUID restaurantId, UUID tableId, String tableLabel, int sequence,
            String status, long total, Instant createdAt) {
        UUID orderId = UUID.randomUUID();
        UUID publicId = UUID.randomUUID();
        LocalDate date = createdAt.atZone(ZoneId.of("Asia/Manila")).toLocalDate();
        String number = "%tY%<tm%<td-%04d".formatted(date, sequence);
        String token = UUID.randomUUID().toString().replace("-", "") + "abcdefghijk";
        List<String> path = "PAYMENT_FAILED".equals(status)
                ? List.of("AWAITING_PAYMENT", "PAYMENT_FAILED")
                : CHAIN.subList(0, CHAIN.indexOf(status) + 1);
        long version = path.size() - 1;
        UUID chairId = jdbc.queryForObject("select id from dining_chairs where table_id = ? order by display_order limit 1",
                UUID.class, tableId);
        jdbc.update("insert into orders (id, restaurant_id, public_id, table_id, table_label, chair_id, chair_label, "
                + "restaurant_name, order_number, order_date, status, version, total_centavos, client_request_id, "
                + "request_fingerprint, access_token_hash, access_token_key_version, access_token_nonce, "
                + "access_token_ciphertext, created_at, updated_at) values (?, ?, ?, ?, ?, ?, 'Chair 01', 'Casa', "
                + "?, ?, ?, ?, ?, ?, ?, ?, 1, decode('000000000000000000000000', 'hex'), ?, ?, ?)",
                orderId, restaurantId, publicId, tableId, tableLabel, chairId, number, date, status, version, total,
                UUID.randomUUID(), new byte[32], sha256(token.getBytes(StandardCharsets.US_ASCII)), new byte[59],
                java.sql.Timestamp.from(createdAt), java.sql.Timestamp.from(createdAt));
        for (int i = 0; i < path.size(); i++) {
            jdbc.update("insert into order_status_events (id, restaurant_id, order_id, sequence, status, occurred_at) "
                    + "values (?, ?, ?, ?, ?, ?)", UUID.randomUUID(), restaurantId, orderId, i + 1, path.get(i),
                    java.sql.Timestamp.from(createdAt.plusSeconds(60L * i)));
        }
        lines(jdbc, restaurantId, orderId, total);
        return new Seeded(restaurantId, orderId, publicId, number, token, version);
    }

    /** One line (with a note and one chosen option) priced at the whole order total, and a second plain line. */
    private static void lines(JdbcTemplate jdbc, UUID restaurantId, UUID orderId, long total) {
        UUID category = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", category, restaurantId, "Mains " + category);
        UUID product = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, display_position, "
                + "available) values (?, ?, ?, ?, 10000, 0, true)", product, restaurantId, category,
                "Sinigang " + product);
        UUID group = UUID.randomUUID();
        jdbc.update("insert into modifier_groups (id, restaurant_id, product_id, name, min_selections, "
                + "max_selections, display_position) values (?, ?, ?, 'Spice', 0, 1, 0)", group, restaurantId, product);
        UUID option = UUID.randomUUID();
        jdbc.update("insert into modifier_options (id, restaurant_id, group_id, name, price_delta_centavos, "
                + "display_position, available) values (?, ?, ?, 'Extra hot', 500, 0, true)", option, restaurantId,
                group);
        UUID first = UUID.randomUUID();
        jdbc.update("insert into order_items (id, restaurant_id, order_id, position, product_id, product_name, "
                + "unit_price_centavos, quantity, note, line_total_centavos) values (?, ?, ?, 0, ?, 'Sinigang', "
                + "10000, 2, 'no onions', 21000)", first, restaurantId, orderId, product);
        jdbc.update("insert into order_item_modifiers (id, restaurant_id, order_id, order_item_id, position, "
                + "group_id, group_name, option_id, option_name, price_delta_centavos) values (?, ?, ?, ?, 0, ?, "
                + "'Spice', ?, 'Extra hot', 500)", UUID.randomUUID(), restaurantId, orderId, first, group, option);
        jdbc.update("insert into order_items (id, restaurant_id, order_id, position, product_id, product_name, "
                + "unit_price_centavos, quantity, note, line_total_centavos) values (?, ?, ?, 1, ?, 'Sinigang', "
                + "10000, 1, null, 10000)", UUID.randomUUID(), restaurantId, orderId, product);
    }

    /** A payment of an order in {@code status} with a stored PayMongo checkout session. */
    public static UUID payment(JdbcTemplate jdbc, Seeded order, String environment, String status, long amount,
            Instant createdAt) {
        UUID id = UUID.randomUUID();
        String session = "cs_" + UUID.randomUUID().toString().replace("-", "");
        boolean paid = "PAID".equals(status);
        jdbc.update("insert into payments (id, restaurant_id, order_id, provider, environment, status, "
                + "amount_centavos, provider_session_id, checkout_url, attempt_count, provider_payment_id, paid_at, "
                + "created_at, updated_at) values (?, ?, ?, 'PAYMONGO', ?, ?, ?, ?, ?, 1, ?, ?, ?, ?)",
                id, order.restaurantId(), order.orderId(), environment, status, amount, session,
                "https://checkout.paymongo.com/" + session + "#frag",
                paid ? "pay_" + UUID.randomUUID().toString().replace("-", "") : null,
                paid ? java.sql.Timestamp.from(createdAt.plusSeconds(30)) : null,
                java.sql.Timestamp.from(createdAt), java.sql.Timestamp.from(createdAt));
        return id;
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
