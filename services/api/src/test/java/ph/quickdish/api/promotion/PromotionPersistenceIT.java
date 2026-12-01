package ph.quickdish.api.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class PromotionPersistenceIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;

    private UUID restaurantId;
    private UUID otherRestaurantId;
    private UUID productId;
    private UUID otherProductId;
    private UUID categoryId;
    private UUID tableId;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        restaurantId = restaurant("casa-verde", "Casa Verde");
        otherRestaurantId = restaurant("casa-azul", "Casa Azul");
        categoryId = category(restaurantId, "Mains");
        productId = product(restaurantId, categoryId, "Meal");
        UUID otherCategoryId = category(otherRestaurantId, "Drinks");
        otherProductId = product(otherRestaurantId, otherCategoryId, "Tea");
        tableId = diningTable(restaurantId, "Table 1");
    }

    @Test
    void publishedRevisionCannotChangeOrDelete() {
        UUID promotionId = promotion(restaurantId, "Happy Hour", "PUBLISHED");
        revision(restaurantId, promotionId, 1, "PERCENTAGE", 2_000, null, true);

        assertThatThrownBy(() -> jdbc.update("""
                update promotion_revisions
                   set minimum_spend_centavos = 50000
                 where restaurant_id = ? and promotion_id = ? and revision_number = 1
                """, restaurantId, promotionId)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                delete from promotion_revisions
                 where restaurant_id = ? and promotion_id = ? and revision_number = 1
                """, restaurantId, promotionId)).isInstanceOf(DataAccessException.class);
    }

    @Test
    void codeIsUniqueWithinOneRestaurantOnly() {
        UUID first = promotion(restaurantId, "Lunch", "PUBLISHED");
        UUID second = promotion(restaurantId, "Dinner", "PUBLISHED");
        UUID foreign = promotion(otherRestaurantId, "Lunch", "PUBLISHED");
        revision(restaurantId, first, 1, "FIXED_AMOUNT", null, 10_000L, false);
        revision(restaurantId, second, 1, "FIXED_AMOUNT", null, 10_000L, false);
        revision(otherRestaurantId, foreign, 1, "FIXED_AMOUNT", null, 10_000L, false);

        code(restaurantId, first, 1, "QUICK100", true);
        assertThatThrownBy(() -> code(restaurantId, second, 1, "QUICK100", true))
                .isInstanceOf(DataAccessException.class);
        code(otherRestaurantId, foreign, 1, "QUICK100", true);

        assertThat(jdbc.queryForObject(
                "select count(*) from promotion_codes where normalized_code = 'QUICK100'", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void targetMustBelongToRevisionRestaurant() {
        UUID promotionId = promotion(restaurantId, "Meal Deal", "DRAFT");
        revision(restaurantId, promotionId, 1, "PERCENTAGE", 1_000, null, false);

        assertThatThrownBy(() -> jdbc.update("""
                insert into promotion_targets
                  (id, restaurant_id, promotion_id, revision_number, purpose, product_id)
                values (?, ?, ?, 1, 'INCLUDE', ?)
                """, UUID.randomUUID(), restaurantId, promotionId, otherProductId))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                insert into promotion_targets
                  (id, restaurant_id, promotion_id, revision_number, purpose, product_id, category_id)
                values (?, ?, ?, 1, 'INCLUDE', ?, ?)
                """, UUID.randomUUID(), restaurantId, promotionId, productId, categoryId))
                .isInstanceOf(DataAccessException.class);

        jdbc.update("""
                insert into promotion_targets
                  (id, restaurant_id, promotion_id, revision_number, purpose, table_id)
                values (?, ?, ?, 1, 'INCLUDE', ?)
                """, UUID.randomUUID(), restaurantId, promotionId, tableId);
        assertThat(jdbc.queryForObject("select count(*) from promotion_targets", Integer.class)).isOne();
    }

    @Test
    void scheduleRejectsOvernightWindow() {
        UUID promotionId = promotion(restaurantId, "Late Deal", "DRAFT");
        revision(restaurantId, promotionId, 1, "PERCENTAGE", 1_000, null, false);

        assertThatThrownBy(() -> schedule(restaurantId, promotionId, 1, 5, "22:00", "02:00"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> schedule(restaurantId, promotionId, 1, 5, "14:00", "14:00"))
                .isInstanceOf(DataAccessException.class);
        schedule(restaurantId, promotionId, 1, 5, "14:00", "17:00");

        assertThat(jdbc.queryForObject("select count(*) from promotion_schedules", Integer.class)).isOne();
    }

    @Test
    void targetCannotBeReparentedFromOrIntoPublishedRevision() {
        UUID promotionId = promotionWithPublishedAndDraftRevisions("Target Reparenting");
        UUID publishedTargetId = UUID.randomUUID();
        UUID draftTargetId = UUID.randomUUID();
        productTarget(publishedTargetId, promotionId, 1);
        tableTarget(draftTargetId, promotionId, 2);
        publishRevision(promotionId, 1);

        assertThatThrownBy(() -> reparent("promotion_targets", publishedTargetId, 2))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> reparent("promotion_targets", draftTargetId, 1))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void scheduleCannotBeReparentedFromOrIntoPublishedRevision() {
        UUID promotionId = promotionWithPublishedAndDraftRevisions("Schedule Reparenting");
        UUID publishedScheduleId = UUID.randomUUID();
        UUID draftScheduleId = UUID.randomUUID();
        schedule(publishedScheduleId, promotionId, 1, 1);
        schedule(draftScheduleId, promotionId, 2, 2);
        publishRevision(promotionId, 1);

        assertThatThrownBy(() -> reparent("promotion_schedules", publishedScheduleId, 2))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> reparent("promotion_schedules", draftScheduleId, 1))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void codeCannotBeReparentedFromOrIntoPublishedRevision() {
        UUID sourcePromotionId = promotionWithPublishedAndDraftRevisions("Code Reparenting From Published");
        UUID publishedCodeId = UUID.randomUUID();
        codeWithId(publishedCodeId, sourcePromotionId, 1, "PUBLISHED", false);
        publishRevision(sourcePromotionId, 1);

        assertThatThrownBy(() -> reparent("promotion_codes", publishedCodeId, 2))
                .isInstanceOf(DataAccessException.class);

        UUID destinationPromotionId = promotionWithPublishedAndDraftRevisions("Code Reparenting Into Published");
        UUID draftCodeId = UUID.randomUUID();
        codeWithId(draftCodeId, destinationPromotionId, 2, "DRAFT", false);
        publishRevision(destinationPromotionId, 1);

        assertThatThrownBy(() -> reparent("promotion_codes", draftCodeId, 1))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void archiveKeepsHistoricalRevision() {
        UUID promotionId = promotion(restaurantId, "December Deal", "PUBLISHED");
        revision(restaurantId, promotionId, 1, "PERCENTAGE", 1_500, null, true);

        jdbc.update("update promotions set lifecycle = 'ARCHIVED', updated_at = now() "
                + "where restaurant_id = ? and id = ?", restaurantId, promotionId);

        assertThat(jdbc.queryForObject("""
                select count(*) from promotion_revisions
                 where restaurant_id = ? and promotion_id = ? and revision_number = 1
                """, Integer.class, restaurantId, promotionId)).isOne();
        assertThatThrownBy(() -> jdbc.update(
                "delete from promotions where restaurant_id = ? and id = ?", restaurantId, promotionId))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void schemaKeepsTenantForeignKeysFirstAndRejectsNegativeRewards() {
        List<String> foreignKeys = jdbc.queryForList("""
                select pg_get_constraintdef(c.oid)
                  from pg_constraint c
                  join pg_class t on t.oid = c.conrelid
                 where c.contype = 'f'
                   and t.relname in ('promotion_revisions', 'promotion_targets',
                                     'promotion_schedules', 'promotion_codes')
                   and pg_get_constraintdef(c.oid) like 'FOREIGN KEY%'
                """, String.class);
        assertThat(foreignKeys).isNotEmpty().allMatch(definition -> definition.startsWith("FOREIGN KEY (restaurant_id"));

        UUID promotionId = promotion(restaurantId, "Invalid", "DRAFT");
        assertThatThrownBy(() -> revision(
                restaurantId, promotionId, 1, "PERCENTAGE", -1, null, false))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> revision(
                restaurantId, promotionId, 1, "PERCENTAGE", 10_001, null, false))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> revision(
                restaurantId, promotionId, 1, "FIXED_AMOUNT", null, -1L, false))
                .isInstanceOf(DataAccessException.class);
    }

    private UUID promotionWithPublishedAndDraftRevisions(String name) {
        UUID promotionId = promotion(restaurantId, name, "PUBLISHED");
        revision(restaurantId, promotionId, 1, "PERCENTAGE", 1_000, null, false);
        revision(restaurantId, promotionId, 2, "PERCENTAGE", 1_000, null, false);
        return promotionId;
    }

    private void publishRevision(UUID promotionId, int revisionNumber) {
        jdbc.update("""
                update promotion_revisions
                   set published_at = now()
                 where restaurant_id = ? and promotion_id = ? and revision_number = ?
                """, restaurantId, promotionId, revisionNumber);
    }

    private void productTarget(UUID id, UUID promotionId, int revisionNumber) {
        jdbc.update("""
                insert into promotion_targets
                  (id, restaurant_id, promotion_id, revision_number, purpose, product_id)
                values (?, ?, ?, ?, 'INCLUDE', ?)
                """, id, restaurantId, promotionId, revisionNumber, productId);
    }

    private void tableTarget(UUID id, UUID promotionId, int revisionNumber) {
        jdbc.update("""
                insert into promotion_targets
                  (id, restaurant_id, promotion_id, revision_number, purpose, table_id)
                values (?, ?, ?, ?, 'INCLUDE', ?)
                """, id, restaurantId, promotionId, revisionNumber, tableId);
    }

    private void reparent(String table, UUID id, int revisionNumber) {
        String sql = switch (table) {
            case "promotion_targets" -> "update promotion_targets set revision_number = ? where id = ?";
            case "promotion_schedules" -> "update promotion_schedules set revision_number = ? where id = ?";
            case "promotion_codes" -> "update promotion_codes set revision_number = ? where id = ?";
            default -> throw new IllegalArgumentException("Unsupported promotion child table: " + table);
        };
        jdbc.update(sql, revisionNumber, id);
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private UUID category(UUID tenant, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", id, tenant, name);
        return id;
    }

    private UUID product(UUID tenant, UUID category, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                + "display_position, available) values (?, ?, ?, ?, 10000, 0, true)", id, tenant, category, name);
        return id;
    }

    private UUID diningTable(UUID tenant, String label) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into dining_tables
                  (id, restaurant_id, label, scene_token_hash, scene_token_key_version,
                   scene_token_nonce, scene_token_ciphertext)
                values (?, ?, ?, sha256(gen_random_uuid()::text::bytea), 1,
                        decode('000000000000000000000000', 'hex'), '\\x01'::bytea)
                """, id, tenant, label);
        return id;
    }

    private UUID promotion(UUID tenant, String name, String lifecycle) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into promotions (id, restaurant_id, name, lifecycle) values (?, ?, ?, ?)",
                id, tenant, name, lifecycle);
        return id;
    }

    private void revision(UUID tenant, UUID promotion, int number, String type,
            Integer basisPoints, Long fixedCentavos, boolean published) {
        jdbc.update("""
                insert into promotion_revisions
                  (id, restaurant_id, promotion_id, revision_number, name, promotion_type, activation_mode,
                   stacking_policy, priority, starts_at, ends_at, minimum_spend_centavos,
                   percentage_basis_points, fixed_discount_centavos, include_add_ons, published_at)
                values (?, ?, ?, ?, 'Offer', ?, 'AUTOMATIC', 'EXCLUSIVE', 100,
                        '2026-12-01T00:00:00Z', '2027-01-01T00:00:00Z', 0,
                        ?, ?, false, case when ? then now() else null end)
                """, UUID.randomUUID(), tenant, promotion, number, type, basisPoints, fixedCentavos, published);
    }

    private void code(UUID tenant, UUID promotion, int revision, String normalizedCode, boolean active) {
        code(UUID.randomUUID(), tenant, promotion, revision, normalizedCode, active);
    }

    private void codeWithId(UUID id, UUID promotion, int revision, String normalizedCode, boolean active) {
        code(id, restaurantId, promotion, revision, normalizedCode, active);
    }

    private void code(UUID id, UUID tenant, UUID promotion, int revision, String normalizedCode, boolean active) {
        jdbc.update("""
                insert into promotion_codes
                  (id, restaurant_id, promotion_id, revision_number, normalized_code, active)
                values (?, ?, ?, ?, ?, ?)
                """, id, tenant, promotion, revision, normalizedCode, active);
    }

    private void schedule(UUID tenant, UUID promotion, int revision, int dayOfWeek,
            String startsAt, String endsAt) {
        schedule(UUID.randomUUID(), tenant, promotion, revision, dayOfWeek, startsAt, endsAt);
    }

    private void schedule(UUID id, UUID promotion, int revision, int dayOfWeek) {
        schedule(id, restaurantId, promotion, revision, dayOfWeek, "14:00", "17:00");
    }

    private void schedule(UUID id, UUID tenant, UUID promotion, int revision, int dayOfWeek,
            String startsAt, String endsAt) {
        jdbc.update("""
                insert into promotion_schedules
                  (id, restaurant_id, promotion_id, revision_number, day_of_week, local_start_time, local_end_time)
                values (?, ?, ?, ?, ?, cast(? as time), cast(? as time))
                """, id, tenant, promotion, revision, dayOfWeek, startsAt, endsAt);
    }
}
