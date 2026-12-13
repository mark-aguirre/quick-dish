package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.kitchen.KitchenFixtures;

/**
 * The two most recent migrations against a database that already has a restaurant's life in it. Every other test
 * migrates from an empty schema, which cannot show whether a step is safe on populated data: this one runs Flyway
 * to {@code V24}, seeds a realistic tenant, then migrates one step at a time and asserts that nothing was lost,
 * that every existing restaurant is still taking orders and still has its people, and that the new rules hold from
 * the first moment.
 *
 * <p>{@code V26} is the one with a destructive statement in it — {@code staff_users.enabled} is dropped — so its
 * cases check the backfill both ways round against staff who were there before the step ran.
 */
@Testcontainers
class MigrationOnPopulatedDataIT {

    /** Everything a tenant owns that must survive the step, with the count expected afterwards. */
    private static final List<String> SEEDED_TABLES = List.of("restaurants", "staff_users", "categories", "products",
            "product_images", "dining_tables", "dining_chairs", "orders", "order_items", "order_status_events",
            "payments", "promotions");

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private DataSource dataSource;
    private JdbcTemplate jdbc;
    private UUID restaurantId;
    private UUID imageId;

    @BeforeEach
    void migrateToTheVersionBeforeTheSettings() {
        DriverManagerDataSource source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword());
        source.setDriverClassName("org.postgresql.Driver");
        dataSource = source;
        jdbc = new JdbcTemplate(source);
        flyway("24").clean();
        assertThat(flyway("24").migrate().targetSchemaVersion).isEqualTo("24");
        seedOneRestaurantsWorkingDay();
    }

    @Test
    void theStepAddsTheSettingsWithoutLosingAnythingThatWasAlreadyThere() {
        Map<String, Integer> before = counts();

        assertThat(flyway("25").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForObject("select version from flyway_schema_history order by installed_rank desc "
                + "limit 1", String.class)).isEqualTo("25");
        Map<String, Object> restaurant = jdbc.queryForMap("select * from restaurants");
        assertThat(restaurant.get("slug")).isEqualTo("casa-verde");
        assertThat(restaurant.get("name")).isEqualTo("Casa Verde");
        assertThat(jdbc.queryForObject("select status from orders", String.class)).isEqualTo("NEW");
        assertThat(jdbc.queryForObject("select status from payments", String.class)).isEqualTo("PAID");
    }

    @Test
    void everyRestaurantThatAlreadyExistedKeepsTakingOrdersWithNoLogoHoursOrMethodChoice() {
        flyway("25").migrate();

        Map<String, Object> restaurant = jdbc.queryForMap("select accepting_orders, ordering_paused_at, "
                + "ordering_pause_note, logo_image_id, enabled_payment_methods from restaurants");

        assertThat(restaurant.get("accepting_orders")).isEqualTo(true);
        assertThat(restaurant.get("ordering_paused_at")).isNull();
        assertThat(restaurant.get("ordering_pause_note")).isNull();
        assertThat(restaurant.get("logo_image_id")).isNull();
        assertThat(restaurant.get("enabled_payment_methods")).isNull();
        assertThat(jdbc.queryForObject("select count(*) from restaurant_opening_hours", Integer.class))
                .as("no hours are invented for a restaurant that never published any").isZero();
    }

    @Test
    void theNewLogoRuleHoldsFromTheFirstMomentForDataThatWasAlreadyThere() {
        UUID other = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-azul', 'Casa Azul', true)",
                other);
        UUID foreignImage = UUID.randomUUID();
        jdbc.update("insert into product_images (id, restaurant_id, object_key, content_type, size_bytes) "
                + "values (?, ?, ?, 'image/png', 10)", foreignImage, other,
                "restaurants/%s/products/%s.png".formatted(other, foreignImage));

        flyway("25").migrate();

        assertThat(jdbc.update("update restaurants set logo_image_id = null where id = ?", restaurantId))
                .as("a null logo is always accepted").isEqualTo(1);
        assertThat(jdbc.update("update restaurants set logo_image_id = ? where id = ?", imageId, restaurantId))
                .as("one of the restaurant's own images is accepted").isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("update restaurants set logo_image_id = ? where id = ?",
                foreignImage, restaurantId))
                .as("another restaurant's image is not representable")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theNewPauseAndMethodRulesAreEnforcedByTheDatabaseItself() {
        flyway("25").migrate();

        assertThatThrownBy(() -> jdbc.update(
                "update restaurants set accepting_orders = false where id = ?", restaurantId))
                .as("a pause without a time is a half-written state")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update restaurants set ordering_pause_note = 'Back soon' where id = ?",
                restaurantId))
                .as("an open restaurant has no diner message")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update restaurants set accepting_orders = false, "
                + "ordering_paused_at = now(), ordering_pause_note = '  ' where id = ?", restaurantId))
                .as("a blank message is no message")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update restaurants set enabled_payment_methods = "
                + "array['bitcoin']::text[] where id = ?", restaurantId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update restaurants set enabled_payment_methods = "
                + "array[]::text[] where id = ?", restaurantId))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(jdbc.update("update restaurants set accepting_orders = false, ordering_paused_at = now(), "
                + "ordering_pause_note = 'Back in 15 minutes.' where id = ?", restaurantId)).isEqualTo(1);
        assertThat(jdbc.update("update restaurants set enabled_payment_methods = array['card', 'gcash']::text[] "
                + "where id = ?", restaurantId)).isEqualTo(1);
    }

    @Test
    void theOpeningHoursTableArrivesEmptyAndTenantOwnedWithItsOwnCascade() {
        flyway("25").migrate();
        UUID windowId = UUID.randomUUID();

        assertThat(jdbc.update("insert into restaurant_opening_hours (id, restaurant_id, day_of_week, opens_minute, "
                + "closes_minute) values (?, ?, 1, 660, 1320)", windowId, restaurantId)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("insert into restaurant_opening_hours (id, restaurant_id, day_of_week, "
                + "opens_minute, closes_minute) values (?, ?, 1, 660, 1320)", UUID.randomUUID(), restaurantId))
                .as("one day cannot start twice at the same minute")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("insert into restaurant_opening_hours (id, restaurant_id, day_of_week, "
                + "opens_minute, closes_minute) values (?, ?, 1, 660, 660)", UUID.randomUUID(), restaurantId))
                .isInstanceOf(DataIntegrityViolationException.class);

        // A tenant that owns nothing else, so the delete shows the hours' own cascade and nothing else's.
        UUID bare = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-bare', 'Casa Bare', true)",
                bare);
        jdbc.update("insert into restaurant_opening_hours (id, restaurant_id, day_of_week, opens_minute, "
                + "closes_minute) values (?, ?, 2, 600, 1200)", UUID.randomUUID(), bare);

        jdbc.update("delete from restaurants where id = ?", bare);

        assertThat(jdbc.queryForObject("select count(*) from restaurant_opening_hours where restaurant_id = ?",
                Integer.class, bare)).as("hours belong to their restaurant and go with it").isZero();
        assertThat(jdbc.queryForObject("select count(*) from restaurant_opening_hours", Integer.class)).isEqualTo(1);
    }

    @Test
    void theStepIsRepeatableOnAnAlreadyMigratedDatabase() {
        flyway("25").migrate();

        assertThat(flyway("25").migrate().migrationsExecuted).isZero();
        assertThat(flyway("25").info().current().getVersion().getVersion()).isEqualTo("25");
        assertThat(counts().get("orders")).isEqualTo(1);
    }

    // ------------------------------------------------------- V25 to V26: staff status, links and the change log

    @Test
    void theStaffStepCarriesTheMeaningOfEnabledIntoTheNewStatusColumnWithoutLosingAnyone() {
        migrateToTheVersionBeforeTheStaffStep();
        UUID dismissed = seedStaffAtV25("dismissed@casa.test", false);
        UUID working = seedStaffAtV25("cook@casa.test", true);
        Map<String, Integer> before = counts();

        assertThat(flyway("26").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).as("nobody is lost and nothing else is touched").isEqualTo(before);
        assertThat(jdbc.queryForObject("select status from staff_users where id = ?", String.class, working))
                .isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("select status from staff_users where id = ?", String.class, dismissed))
                .isEqualTo("DEACTIVATED");
        assertThat(jdbc.queryForObject("select status from staff_users where email = 'owner@casa.test'",
                String.class)).as("the restaurant's owner can still sign in").isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("select count(*) from staff_users where status is null", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.columns
                where table_name = 'staff_users' and column_name = 'enabled'
                """, Integer.class)).as("the boolean it replaced is gone").isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.columns
                where table_name = 'staff_users' and column_name = 'status' and is_nullable = 'NO'
                """, Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select password_hash from staff_users where id = ?", String.class, working))
                .as("an existing password is untouched, so everyone's sign-in keeps working")
                .isEqualTo("{argon2id}$argon2id$seeded");
    }

    @Test
    void theNewStatusRulesHoldFromTheFirstMomentForStaffThatWereAlreadyThere() {
        migrateToTheVersionBeforeTheStaffStep();
        UUID working = seedStaffAtV25("cook@casa.test", true);

        flyway("26").migrate();

        assertThatThrownBy(() -> jdbc.update("update staff_users set status = 'SUSPENDED' where id = ?", working))
                .as("a status the code cannot hold").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update staff_users set password_hash = null where id = ?", working))
                .as("an active member always has a credential")
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(jdbc.update("update staff_users set status = 'INVITED', password_hash = null where id = ?",
                working)).as("a member may be returned to waiting for a link").isEqualTo(1);
        assertThat(jdbc.update("update staff_users set status = 'DEACTIVATED' where id = ?", working)).isEqualTo(1);
    }

    @Test
    void theLinkTableAndTheChangeLogArriveEmptyTenantOwnedAndEnforcingTheirOwnRules() {
        migrateToTheVersionBeforeTheStaffStep();
        UUID working = seedStaffAtV25("cook@casa.test", true);

        flyway("26").migrate();

        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens", Integer.class))
                .as("no link is invented for staff who never needed one").isZero();
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events", Integer.class))
                .as("the log starts at the first change made after the step").isZero();

        byte[] digest = new byte[32];
        Arrays.fill(digest, (byte) 1);
        assertThat(jdbc.update("""
                insert into staff_credential_tokens (id, restaurant_id, user_id, purpose, token_hash, expires_at)
                values (?, ?, ?, 'PASSWORD_RESET', ?, now() + interval '1 hour')
                """, UUID.randomUUID(), restaurantId, working, digest)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("""
                insert into staff_credential_tokens (id, restaurant_id, user_id, purpose, token_hash, expires_at)
                values (?, ?, ?, 'PASSWORD_RESET', ?, now() + interval '1 hour')
                """, UUID.randomUUID(), restaurantId, working, digest))
                .as("one live link per member and purpose").isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("""
                insert into staff_change_events (id, restaurant_id, actor_user_id, subject_user_id, action,
                    previous_roles, new_roles)
                values (?, ?, ?, ?, 'ROLES_CHANGED', array['KITCHEN'], array['ADMIN','KITCHEN'])
                """, UUID.randomUUID(), restaurantId, working, working)).isEqualTo(1);

        // A tenant that owns nothing else, so the delete shows these two tables' own cascade and nothing else's.
        UUID bare = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-bare', 'Casa Bare', true)",
                bare);
        UUID bareStaff = UUID.randomUUID();
        jdbc.update("insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, "
                + "status) values (?, ?, 'owner@bare.test', 'Bare Owner', 'h', array['ADMIN']::text[], 'ACTIVE')",
                bareStaff, bare);
        byte[] bareDigest = new byte[32];
        Arrays.fill(bareDigest, (byte) 2);
        jdbc.update("""
                insert into staff_credential_tokens (id, restaurant_id, user_id, purpose, token_hash, expires_at)
                values (?, ?, ?, 'INVITE', ?, now() + interval '7 days')
                """, UUID.randomUUID(), bare, bareStaff, bareDigest);
        jdbc.update("""
                insert into staff_change_events (id, restaurant_id, actor_user_id, subject_user_id, action)
                values (?, ?, ?, ?, 'DEACTIVATED')
                """, UUID.randomUUID(), bare, bareStaff, bareStaff);

        jdbc.update("delete from restaurants where id = ?", bare);

        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens where restaurant_id = ?",
                Integer.class, bare)).as("a link belongs to its restaurant and goes with it").isZero();
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events where restaurant_id = ?",
                Integer.class, bare)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from staff_credential_tokens", Integer.class))
                .as("the other restaurant's rows are untouched").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from staff_change_events", Integer.class)).isEqualTo(1);
    }

    @Test
    void theStaffStepIsRepeatableOnAnAlreadyMigratedDatabase() {
        migrateToTheVersionBeforeTheStaffStep();
        seedStaffAtV25("cook@casa.test", true);
        flyway("26").migrate();

        assertThat(flyway("26").migrate().migrationsExecuted).isZero();
        assertThat(flyway("26").info().current().getVersion().getVersion()).isEqualTo("26");
        assertThat(counts().get("staff_users")).isEqualTo(2);
        assertThat(counts().get("orders")).isEqualTo(1);
    }

    private void migrateToTheVersionBeforeTheStaffStep() {
        assertThat(flyway("25").migrate().migrationsExecuted).isEqualTo(1);
    }

    /**
     * Adds a staff member while {@code enabled} still exists, so the backfill has real rows of both kinds to
     * carry over.
     */
    private UUID seedStaffAtV25(String email, boolean enabled) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, "
                + "enabled) values (?, ?, ?, 'Casa Cook', '{argon2id}$argon2id$seeded', array['KITCHEN']::text[], "
                + "?)", id, restaurantId, email, enabled);
        return id;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target(target)
                .cleanDisabled(false)
                .load();
    }

    /** A restaurant with staff, a menu with a photo, a table with chairs, and one paid order. */
    private void seedOneRestaurantsWorkingDay() {
        restaurantId = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-verde', 'Casa Verde', true)",
                restaurantId);
        jdbc.update("insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles) "
                + "values (?, ?, 'owner@casa.test', 'Casa Owner', '{argon2id}$argon2id$seeded', "
                + "array['ADMIN']::text[])", UUID.randomUUID(), restaurantId);
        imageId = UUID.randomUUID();
        jdbc.update("insert into product_images (id, restaurant_id, object_key, content_type, size_bytes) "
                + "values (?, ?, ?, 'image/png', 2048)", imageId, restaurantId,
                "restaurants/%s/products/%s.png".formatted(restaurantId, imageId));
        UUID tableId = KitchenFixtures.table(jdbc, restaurantId, "Table 7");
        KitchenFixtures.Seeded order = KitchenFixtures.order(jdbc, restaurantId, tableId, "Table 7", 1, "NEW",
                31_000L, Instant.parse("2026-12-11T04:00:00Z"));
        KitchenFixtures.payment(jdbc, order, "TEST", "PAID", 31_000L, Instant.parse("2026-12-11T04:01:00Z"));
        jdbc.update("update products set image_id = ? where restaurant_id = ?", imageId, restaurantId);
        jdbc.update("insert into promotions (id, restaurant_id, name, lifecycle) "
                + "values (?, ?, 'Merienda 20', 'PUBLISHED')", UUID.randomUUID(), restaurantId);
    }

    private Map<String, Integer> counts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String table : SEEDED_TABLES) {
            counts.put(table, jdbc.queryForObject("select count(*) from " + table, Integer.class));
        }
        return counts;
    }
}
