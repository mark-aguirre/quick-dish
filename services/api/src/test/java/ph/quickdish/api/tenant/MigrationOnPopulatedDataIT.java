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

    /** The provider's own payment id shape, and the one the fake gateway generates (§8); both must index. */
    private static final String REAL_PAYMENT_ID = "pay_BeforeTheRefundStep01";
    private static final String FAKE_PAYMENT_ID = "pay_fake_0123456789abcdef";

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

    // ------------------------------------------------------- V26 to V27: refunds, voids and the paid cancel

    @Test
    void theRefundStepAddsItsColumnsAndTablesWithoutTouchingAnythingThatWasAlreadyThere() {
        migrateToTheVersionBeforeTheRefundStep();
        seedTheRefundEraAtV26();
        Map<String, Integer> before = counts();

        assertThat(flyway("27").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        // Both new payment counters arrive at zero, which is what payments_refund_within_amount needs.
        assertThat(jdbc.queryForList("select refunded_centavos + refund_pending_centavos from payments",
                Long.class)).containsOnly(0L);
        // A constant default, so every snapshot that was already there is a charge.
        assertThat(jdbc.queryForList("select distinct kind from calculation_snapshots", String.class))
                .containsExactly("CHARGE");
        assertThat(jdbc.queryForObject("select count(*) from order_refunds", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from order_refund_lines", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from order_staff_actions", Integer.class)).isZero();
    }

    @Test
    void theCampaignThatWasAlreadyRedeemedStillProvesOutAgainstTheReplacedReconciliation() {
        migrateToTheVersionBeforeTheRefundStep();
        seedTheRefundEraAtV26();
        flyway("27").migrate();

        // The two new sums are zero for a campaign that existed before the step, so forcing the deferred
        // reconciliation to run over its untouched counters must pass.
        jdbc.update("update promotion_usage_counters set updated_at = updated_at");

        Map<String, Object> counters = jdbc.queryForMap("select redeemed_redemptions, reversed_redemptions, "
                + "reversed_discount_centavos from promotion_usage_counters");
        assertThat(((Number) counters.get("redeemed_redemptions")).longValue()).isOne();
        assertThat(((Number) counters.get("reversed_redemptions")).longValue()).isZero();
        assertThat(((Number) counters.get("reversed_discount_centavos")).longValue()).isZero();
    }

    @Test
    void theNewProviderPaymentKeyAcceptsBothIdShapesAndRefusesASecondClaimOnOne() {
        migrateToTheVersionBeforeTheRefundStep();
        seedTheRefundEraAtV26();
        flyway("27").migrate();

        assertThat(jdbc.queryForList("select provider_payment_id from payments where provider_payment_id "
                + "is not null order by provider_payment_id", String.class))
                .containsExactly(FAKE_PAYMENT_ID, REAL_PAYMENT_ID);

        // A second payment of the same restaurant claiming an id another row already holds.
        assertThatThrownBy(() -> jdbc.update("update payments set provider_payment_id = ? "
                + "where provider_payment_id = ?", REAL_PAYMENT_ID, FAKE_PAYMENT_ID))
                .isInstanceOf(DataIntegrityViolationException.class);
        // The many null ids are not indexed at all, so they do not collide with each other.
        jdbc.update("update payments set provider_payment_id = null");
        assertThat(jdbc.queryForObject("select count(*) from payments where provider_payment_id is null",
                Integer.class)).isEqualTo(2);
    }

    @Test
    void theAttributionIndexIsSwappedForOneThatAdmitsAReversedRow() {
        migrateToTheVersionBeforeTheRefundStep();
        seedTheRefundEraAtV26();
        assertThat(indexNames()).contains("promotion_reservations_redeemed_idx");

        flyway("27").migrate();

        assertThat(indexNames()).contains("promotion_reservations_attributed_idx")
                .doesNotContain("promotion_reservations_redeemed_idx");
        assertThat(jdbc.queryForObject("select indexdef from pg_indexes "
                + "where indexname = 'promotion_reservations_attributed_idx'", String.class))
                .contains("(restaurant_id, promotion_id, settled_at)").contains("REDEEMED").contains("REVERSED");
    }

    @Test
    void theNewRefundRulesAreEnforcedByTheDatabaseItselfFromTheFirstMoment() {
        migrateToTheVersionBeforeTheRefundStep();
        seedTheRefundEraAtV26();
        flyway("27").migrate();

        // More than the payment took can never be recorded, whatever wrote it.
        assertThatThrownBy(() -> jdbc.update("update payments set refunded_centavos = amount_centavos + 1 "
                + "where provider_payment_id = ?", REAL_PAYMENT_ID))
                .isInstanceOf(DataIntegrityViolationException.class);
        // The order status set only grew: the new value is allowed and the one this product does not have is not.
        jdbc.update("update orders set status = 'CANCELLED'");
        assertThatThrownBy(() -> jdbc.update("update orders set status = 'REFUNDED'"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theInboxTakesARefundEventWithNoSessionAndRefusesOneThatNamesNothing() {
        migrateToTheVersionBeforeTheRefundStep();
        seedTheRefundEraAtV26();
        flyway("27").migrate();
        UUID paymentId = jdbc.queryForObject("select id from payments where provider_payment_id = ?", UUID.class,
                REAL_PAYMENT_ID);

        jdbc.update("""
                insert into payment_webhook_events (id, restaurant_id, payment_id, environment, provider_event_id,
                                                    event_type, provider_session_id, provider_payment_id,
                                                    provider_refund_id, refund_status, refund_amount_centavos,
                                                    payload_sha256, status, next_attempt_at, received_at)
                values (?, ?, ?, 'TEST', 'evt_RefundAfterMigration1', 'payment.refunded', null, ?,
                        'ref_AfterMigration01', 'succeeded', 1000, sha256('body'::bytea), 'PENDING', now(), now())
                """, UUID.randomUUID(), restaurantId, paymentId, REAL_PAYMENT_ID);

        assertThat(jdbc.queryForObject("select count(*) from payment_webhook_events", Integer.class)).isOne();
        assertThatThrownBy(() -> jdbc.update("""
                insert into payment_webhook_events (id, restaurant_id, payment_id, environment, provider_event_id,
                                                    event_type, provider_session_id, provider_payment_id,
                                                    payload_sha256, status, next_attempt_at, received_at)
                values (?, ?, ?, 'TEST', 'evt_RefundNamesNothing01', 'payment.refunded', null, null,
                        sha256('body'::bytea), 'PENDING', now(), now())
                """, UUID.randomUUID(), restaurantId, paymentId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theRefundStepIsRepeatableOnAnAlreadyMigratedDatabase() {
        migrateToTheVersionBeforeTheRefundStep();
        seedTheRefundEraAtV26();
        flyway("27").migrate();

        assertThat(flyway("27").migrate().migrationsExecuted).isZero();
        assertThat(flyway("27").info().current().getVersion().getVersion()).isEqualTo("27");
        // And from nothing at all, which is what a fresh deployment does.
        flyway("27").clean();
        assertThat(flyway("27").migrate().targetSchemaVersion).isEqualTo("27");
        assertThat(jdbc.queryForObject("select count(*) from order_refunds", Integer.class)).isZero();
    }

    private void migrateToTheVersionBeforeTheRefundStep() {
        assertThat(flyway("26").migrate().migrationsExecuted).isEqualTo(2);
    }

    /**
     * What a restaurant that has been taking money looks like the moment before the refund step: a paid order with
     * the provider's own payment id, a second paid order whose fake payment carries the id shape the local stack
     * generates, the calculation each was charged under, and a published campaign with one redeemed reservation
     * and the counters that prove it.
     */
    private void seedTheRefundEraAtV26() {
        UUID firstOrder = jdbc.queryForObject("select id from orders limit 1", UUID.class);
        jdbc.update("update payments set provider_payment_id = ?, paid_at = now() where order_id = ?",
                REAL_PAYMENT_ID, firstOrder);
        chargeSnapshot(firstOrder, 31_000L);

        UUID tableId = jdbc.queryForObject("select id from dining_tables limit 1", UUID.class);
        KitchenFixtures.Seeded second = KitchenFixtures.order(jdbc, restaurantId, tableId, "Table 7", 2, "NEW",
                15_000L, Instant.parse("2026-12-11T05:00:00Z"));
        KitchenFixtures.payment(jdbc, second, "TEST", "PAID", 15_000L, Instant.parse("2026-12-11T05:01:00Z"));
        jdbc.update("update payments set provider = 'FAKE', provider_payment_id = ?, paid_at = now(), "
                + "checkout_url = 'http://localhost:4173/fake-checkout/' || provider_session_id where order_id = ?",
                FAKE_PAYMENT_ID, second.orderId());
        chargeSnapshot(second.orderId(), 15_000L);

        UUID promotionId = jdbc.queryForObject("select id from promotions limit 1", UUID.class);
        jdbc.update("""
                insert into promotion_revisions (id, restaurant_id, promotion_id, revision_number, name,
                                                 promotion_type, activation_mode, stacking_policy, priority,
                                                 starts_at, ends_at, published_at)
                values (?, ?, ?, 1, 'Merienda 20', 'PERCENTAGE', 'AUTOMATIC', 'COMPATIBLE', 100,
                        now() - interval '2 days', now() + interval '2 days', now() - interval '2 days')
                """, UUID.randomUUID(), restaurantId, promotionId);
        UUID applicationId = UUID.randomUUID();
        jdbc.update("""
                insert into order_promotion_applications (id, restaurant_id, order_id, position, promotion_id,
                                                          revision_number, name, promotion_type, activation_mode,
                                                          discount_centavos)
                values (?, ?, ?, 0, ?, 1, 'Merienda 20', 'PERCENTAGE', 'AUTOMATIC', 6000)
                """, applicationId, restaurantId, firstOrder, promotionId);
        jdbc.update("insert into promotion_usage_counters (restaurant_id, promotion_id, redeemed_redemptions, "
                + "redeemed_discount_centavos) values (?, ?, 1, 6000)", restaurantId, promotionId);
        jdbc.update("""
                insert into promotion_reservations (id, restaurant_id, promotion_id, revision_number, order_id,
                                                    application_id, state, holds_capacity, redemptions,
                                                    discount_centavos, reserved_at, expires_at, settled_at)
                values (?, ?, ?, 1, ?, ?, 'REDEEMED', true, 1, 6000, now() - interval '1 hour',
                        now() + interval '1 hour', now() - interval '30 minutes')
                """, UUID.randomUUID(), restaurantId, promotionId, firstOrder, applicationId);
    }

    /** The calculation one order was charged under, with both of the order's pointers moved to it. */
    private void chargeSnapshot(UUID orderId, long payable) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into calculation_snapshots (id, restaurant_id, order_id, calculation_version,
                                                   policy_version, provisional, gross_centavos,
                                                   merchant_discount_centavos, eligible_gross_centavos,
                                                   eligible_base_centavos, vat_exempt_centavos, discount_centavos,
                                                   non_eligible_centavos, payable_centavos, created_at)
                values (?, ?, ?, 'QUICKDISH_CALCULATION_3.0', 'PH_STATUTORY_DISCOUNT_1.0', false, ?, 0, 0, 0, 0, 0,
                        ?, ?, now())
                """, id, restaurantId, orderId, payable, payable, payable);
        jdbc.update("update orders set current_calculation_snapshot_id = ?, frozen_calculation_snapshot_id = ?, "
                + "calculation_frozen_at = now() where id = ?", id, id, orderId);
    }

    private List<String> indexNames() {
        return jdbc.queryForList("select indexname from pg_indexes where tablename = 'promotion_reservations'",
                String.class);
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
