package ph.quickdish.api.tab;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import ph.quickdish.api.diningtable.SceneToken;
import ph.quickdish.api.diningtable.SceneTokenService;

/**
 * The rows a tab test needs underneath it: a restaurant that runs table tabs, a table with chairs that each carry
 * their own scene token, and a few dishes. Everything else a test asserts about is created by the routes
 * themselves, which is the point — a tab, a round, a plan, a share and a payment are all things the product makes.
 */
final class TabItFixtures {

    private TabItFixtures() {
    }

    /** One seeded restaurant, with the scene tokens its chairs answer to. */
    record Scene(UUID restaurantId, UUID tableId, UUID firstChairId, UUID secondChairId, String firstScene,
            String secondScene) {
    }

    static Scene restaurant(JdbcTemplate jdbc, SceneTokenService scenes, String orderingMode) {
        UUID restaurantId = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active, ordering_mode) "
                        + "values (?, ?, 'Casa Verde', true, ?)",
                restaurantId, "casa-verde-" + UUID.randomUUID(), orderingMode);
        UUID tableId = table(jdbc, restaurantId, "Table 7", scenes);
        SceneToken first = scenes.issue();
        UUID firstChair = chair(jdbc, restaurantId, tableId, "Chair 01", 0, first);
        SceneToken second = scenes.issue();
        UUID secondChair = chair(jdbc, restaurantId, tableId, "Chair 02", 1, second);
        return new Scene(restaurantId, tableId, firstChair, secondChair, first.value(), second.value());
    }

    /** A second table of the same restaurant, which a move needs somewhere to move to. */
    static UUID table(JdbcTemplate jdbc, UUID restaurantId, String label, SceneTokenService scenes) {
        UUID tableId = UUID.randomUUID();
        SceneToken token = scenes.issue();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                        + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                        + "values (?, ?, ?, ?, 1, decode('000000000000000000000000', 'hex'), '\\x01'::bytea)",
                tableId, restaurantId, label, token.hash());
        return tableId;
    }

    static UUID chair(JdbcTemplate jdbc, UUID restaurantId, UUID tableId, String label, int order,
            SceneToken token) {
        UUID chairId = UUID.randomUUID();
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, "
                        + "ordering_enabled, scene_token_hash, scene_token_key_version, scene_token_nonce, "
                        + "scene_token_ciphertext, scene_token_issued_at) "
                        + "values (?, ?, ?, ?, ?, true, ?, 1, decode('000000000000000000000000', 'hex'), "
                        + "'\\x01'::bytea, now())",
                chairId, restaurantId, tableId, label, order, token.hash());
        return chairId;
    }

    /** One dish at a whole-peso price, so an even split's arithmetic is readable in the assertions. */
    static UUID dish(JdbcTemplate jdbc, UUID restaurantId, UUID categoryId, String name, long priceCentavos) {
        UUID productId = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                        + "display_position, available) values (?, ?, ?, ?, ?, 0, true)",
                productId, restaurantId, categoryId, name, priceCentavos);
        return productId;
    }

    static UUID category(JdbcTemplate jdbc, UUID restaurantId, String name) {
        UUID categoryId = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", categoryId, restaurantId, name);
        return categoryId;
    }

    /** The body of a round or a checkout: one dish, a given quantity, and the caller's own key. */
    static String roundBody(UUID clientRequestId, UUID productId, int quantity) {
        return "{\"clientRequestId\":\"%s\",\"items\":[{\"productId\":\"%s\",\"quantity\":%d}]}"
                .formatted(clientRequestId, productId, quantity);
    }
}
