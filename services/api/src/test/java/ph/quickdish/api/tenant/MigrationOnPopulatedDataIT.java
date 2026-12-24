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
 * The most recent migrations against a database that already has a restaurant's life in it. Every other test
 * migrates from an empty schema, which cannot show whether a step is safe on populated data: this one runs Flyway
 * to {@code V24}, seeds a realistic tenant, then migrates one step at a time and asserts that nothing was lost,
 * that every existing restaurant is still taking orders and still has its people, and that the new rules hold from
 * the first moment.
 *
 * <p>{@code V26} is the one with a destructive statement in it — {@code staff_users.enabled} is dropped — so its
 * cases check the backfill both ways round against staff who were there before the step ran. {@code V28} is purely
 * additive, so its cases prove the other half of that: every restaurant that was already trading reads
 * {@code VAT_REGISTERED}, no snapshot is rewritten, and the receipt tables arrive empty and already enforcing their
 * rules. {@code V29} is additive in the same way, and its cases hold it to the promise the feature rests on: every
 * existing category stays on the default station and every ticket reads back exactly as it did. {@code V33} adds a
 * second payment model, so its cases prove the first one is untouched: every restaurant still reads
 * {@code PAY_PER_ORDER}, no order belongs to a tab, no payment belongs to a share, the one-payment-per-order rule
 * survives as a partial index, the order audit trail is byte-for-byte unaltered, and the tab's own rules — one live
 * tab per table, no overpayment, shares that sum to their plan — hold from the first moment.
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
    void aCampaignThatWasAlreadyThereStillProvesOutAgainstTheReplacedReconciliation() {
        migrateToTheVersionBeforeTheRefundStep();
        seedTheRefundEraAtV26();
        flyway("27").migrate();

        // Both new counters arrive at zero and an empty REVERSED set sums to zero, so forcing the replaced
        // reconciliation to run over a campaign's untouched counters must pass.
        jdbc.update("update promotion_usage_counters set updated_at = updated_at");

        Map<String, Object> counters = jdbc.queryForMap("select reversed_redemptions, "
                + "reversed_discount_centavos from promotion_usage_counters");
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
                .containsExactly(REAL_PAYMENT_ID, FAKE_PAYMENT_ID);

        // A second payment claiming an id another row of the same provider and environment already holds.
        assertThatThrownBy(() -> jdbc.update("update payments set provider = 'PAYMONGO', provider_payment_id = ?, "
                + "checkout_url = 'https://checkout.paymongo.com/' || provider_session_id "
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

    // --------------------------------------------- V27 to V28: receipts, VAT registration and the tax identity

    @Test
    void theReceiptStepAddsItsColumnsAndTablesWithoutTouchingAnythingThatWasAlreadyThere() {
        migrateToTheVersionBeforeTheReceiptStep();
        seedTheReceiptEraAtV27();
        Map<String, Integer> before = counts();

        assertThat(flyway("28").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForObject("select version from flyway_schema_history order by installed_rank desc "
                + "limit 1", String.class)).isEqualTo("28");
        // The money, the claim and the refund of a restaurant that was already trading are all still exactly there.
        assertThat(jdbc.queryForObject("select payable_centavos from calculation_snapshots where kind = 'CHARGE' "
                + "and order_id = (select id from orders order by created_at limit 1)", Long.class))
                .isEqualTo(31_000L);
        assertThat(jdbc.queryForObject("select status from statutory_claims", String.class)).isEqualTo("VERIFIED");
        assertThat(jdbc.queryForObject("select amount_centavos from order_refunds", Long.class)).isEqualTo(1_000L);
        assertThat(jdbc.queryForObject("select refunded_centavos from payments where id = (select payment_id "
                + "from order_refunds)", Long.class)).isEqualTo(1_000L);
    }

    @Test
    void everyRestaurantThatAlreadyExistedIsVatRegisteredAndCarriesNoTaxIdentityYet() {
        migrateToTheVersionBeforeTheReceiptStep();
        seedTheReceiptEraAtV27();

        flyway("28").migrate();

        Map<String, Object> restaurant = jdbc.queryForMap("select vat_registration, tax_registered_name, tin, "
                + "business_address, branch_code, bir_permit, invoice_series from restaurants");
        assertThat(restaurant.get("vat_registration"))
                .as("every existing restaurant was priced VAT-inclusive, so that is what it still reads")
                .isEqualTo("VAT_REGISTERED");
        assertThat(restaurant.get("tax_registered_name")).isNull();
        assertThat(restaurant.get("tin")).isNull();
        assertThat(restaurant.get("business_address")).isNull();
        assertThat(restaurant.get("branch_code")).isNull();
        assertThat(restaurant.get("bir_permit")).isNull();
        assertThat(restaurant.get("invoice_series")).isNull();
        assertThat(jdbc.queryForObject("select count(*) from restaurants where vat_registration is null",
                Integer.class)).isZero();
    }

    @Test
    void aCalculationThatWasAlreadyChargedKeepsItsMeaningWithoutBeingRewritten() {
        migrateToTheVersionBeforeTheReceiptStep();
        seedTheReceiptEraAtV27();

        flyway("28").migrate();

        // Null is the whole point: no historical snapshot is rewritten, and every reader takes null as
        // VAT_REGISTERED, which is how the amounts beside it were computed.
        assertThat(jdbc.queryForObject("select count(*) from calculation_snapshots "
                + "where vat_registration is not null", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from calculation_snapshots "
                + "where coalesce(vat_registration, 'VAT_REGISTERED') = 'VAT_REGISTERED'", Integer.class))
                .isEqualTo(counts().get("orders") + 1);
        // The null-permissive check was validated by the step itself, so it is enforced and not merely declared.
        assertThat(jdbc.queryForObject("""
                select convalidated from pg_constraint
                where conname = 'calculation_snapshots_vat_registration_valid'
                """, Boolean.class)).isTrue();
        // A snapshot is immutable, so the registration can only ever be written when the row is: the step adds a
        // column no existing row can be made to carry, which is exactly why a null has to mean VAT_REGISTERED.
        assertThatThrownBy(() -> jdbc.update("update calculation_snapshots set vat_registration = 'NON_VAT'"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(insertSnapshot("NON_VAT")).as("a new order of a non-VAT restaurant records it").isEqualTo(1);
        assertThatThrownBy(() -> insertSnapshot("NO_VAT")).as("a registration the code cannot hold")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** A charge snapshot of the first order's restaurant carrying one registration, used to probe the new check. */
    private int insertSnapshot(String vatRegistration) {
        return jdbc.update("""
                insert into calculation_snapshots (id, restaurant_id, order_id, calculation_version,
                    policy_version, provisional, vat_registration, gross_centavos, merchant_discount_centavos,
                    eligible_gross_centavos, eligible_base_centavos, vat_exempt_centavos, discount_centavos,
                    non_eligible_centavos, payable_centavos, created_at)
                select ?, restaurant_id, id, 'QUICKDISH_CALCULATION_3.0', 'PH_STATUTORY_DISCOUNT_1.0', false, ?,
                    1000, 0, 0, 0, 0, 0, 1000, 1000, now()
                  from orders order by created_at limit 1
                """, UUID.randomUUID(), vatRegistration);
    }

    @Test
    void theNewTaxRulesAreEnforcedByTheDatabaseItselfFromTheFirstMoment() {
        migrateToTheVersionBeforeTheReceiptStep();
        seedTheReceiptEraAtV27();
        flyway("28").migrate();

        assertThatThrownBy(() -> jdbc.update("update restaurants set vat_registration = 'EXEMPT' where id = ?",
                restaurantId)).as("a registration the code cannot hold")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update restaurants set tin = '123-456-789' where id = ?",
                restaurantId)).as("a TIN is stored digits-only; formatting is a display concern")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update restaurants set tin = '12345678' where id = ?", restaurantId))
                .as("nine digits, or twelve with the branch suffix")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update restaurants set branch_code = '12' where id = ?",
                restaurantId)).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(jdbc.update("update restaurants set vat_registration = 'NON_VAT', "
                + "tax_registered_name = 'Casa Verde Food Services Inc.', tin = '123456789000', "
                + "business_address = '12 Rizal St, Cebu City', branch_code = '00001', "
                + "bir_permit = 'FP012025-0001-00001', invoice_series = 'SI 000001 to 999999' where id = ?",
                restaurantId)).isEqualTo(1);
    }

    @Test
    void theReceiptTablesArriveEmptyTenantOwnedAndRefusingADocumentThatDoesNotAddUp() {
        migrateToTheVersionBeforeTheReceiptStep();
        seedTheReceiptEraAtV27();
        flyway("28").migrate();
        UUID orderId = jdbc.queryForObject("select id from orders order by created_at limit 1", UUID.class);

        assertThat(jdbc.queryForObject("select count(*) from receipts", Integer.class))
                .as("no receipt is invented for a sale nobody has asked for one for").isZero();
        assertThat(jdbc.queryForObject("select count(*) from receipt_prints", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from restaurant_receipt_counters", Integer.class))
                .as("the counter row is created by the first issue, so no backfill is needed").isZero();

        assertThat(insertReceipt(UUID.randomUUID(), orderId, 1L, "0000000001", 27_679L, 3_321L, 0L)).isEqualTo(1);
        assertThatThrownBy(() -> insertReceipt(UUID.randomUUID(), orderId, 2L, "0000000002", 27_679L, 3_321L, 0L))
                .as("one receipt per order, whatever asks for it")
                .isInstanceOf(DataIntegrityViolationException.class);
        // A document that does not reconcile to what was charged is unrepresentable, not merely unprinted.
        assertThatThrownBy(() -> jdbc.update("update receipts set vat_amount_centavos = 3320"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update receipts set non_vat_sales_centavos = 1"))
                .as("a VAT-registered sale reports no non-VAT sales")
                .isInstanceOf(DataIntegrityViolationException.class);
        // A receipt is a financial record, so nothing deletes one by cascade: both of its keys are NO ACTION
        // ('a'), as V5, V6 and order_refunds already are. Only its own print trail cascades, and only with it.
        assertThat(jdbc.queryForList("select confdeltype from pg_constraint "
                + "where conname in ('receipts_order_fk', 'receipts_snapshot_fk')", String.class))
                .containsExactly("a", "a");
        assertThat(jdbc.queryForObject("select confdeltype from pg_constraint "
                + "where conname = 'receipt_prints_receipt_fk'", String.class)).isEqualTo("c");

        UUID receiptId = jdbc.queryForObject("select id from receipts", UUID.class);
        UUID staffId = jdbc.queryForObject("select id from staff_users where email = 'owner@casa.test'",
                UUID.class);
        assertThat(jdbc.update("insert into receipt_prints (id, restaurant_id, receipt_id, printed_by, "
                + "printed_by_name, reprint) values (?, ?, ?, ?, 'Casa Owner', false)", UUID.randomUUID(),
                restaurantId, receiptId, staffId)).isEqualTo(1);
        assertThat(jdbc.update("insert into receipt_prints (id, restaurant_id, receipt_id, printed_by, "
                + "printed_by_name, reprint) values (?, ?, ?, null, null, true)", UUID.randomUUID(), restaurantId,
                receiptId)).as("a diner's own print names no staff member").isEqualTo(1);

        // A tenant that owns nothing else, so the delete shows the counter's own cascade and nothing else's.
        UUID bare = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-bare', 'Casa Bare', true)",
                bare);
        jdbc.update("insert into restaurant_receipt_counters (restaurant_id, last_number) values (?, 7)", bare);
        jdbc.update("delete from restaurants where id = ?", bare);
        assertThat(jdbc.queryForObject("select count(*) from restaurant_receipt_counters", Integer.class))
                .as("a counter belongs to its restaurant and goes with it").isZero();
        assertThatThrownBy(() -> jdbc.update("insert into restaurant_receipt_counters (restaurant_id, last_number) "
                + "values (?, 0)", restaurantId)).as("the first number issued is one")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aReceiptCanNeverNameAnotherRestaurantsOrderOrCalculation() {
        migrateToTheVersionBeforeTheReceiptStep();
        seedTheReceiptEraAtV27();
        flyway("28").migrate();
        UUID orderId = jdbc.queryForObject("select id from orders order by created_at limit 1", UUID.class);
        UUID other = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-azul', 'Casa Azul', true)",
                other);

        assertThatThrownBy(() -> jdbc.update("""
                insert into receipts (id, restaurant_id, order_id, calculation_snapshot_id, sequence_number,
                    receipt_number, official, vat_registration, registered_name, trade_name, gross_centavos,
                    merchant_discount_centavos, vatable_sales_centavos, vat_amount_centavos,
                    vat_exempt_sales_centavos, zero_rated_sales_centavos, non_vat_sales_centavos,
                    statutory_discount_centavos, total_due_centavos)
                select ?, ?, ?, frozen_calculation_snapshot_id, 1, '0000000001', false, 'VAT_REGISTERED',
                    'Casa Azul', 'Casa Azul', 31000, 0, 27679, 3321, 0, 0, 0, 0, 31000
                  from orders where id = ?
                """, UUID.randomUUID(), other, orderId, orderId))
                .as("another restaurant's order is not representable on a receipt")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theReceiptStepIsRepeatableOnAnAlreadyMigratedDatabase() {
        migrateToTheVersionBeforeTheReceiptStep();
        seedTheReceiptEraAtV27();
        flyway("28").migrate();

        assertThat(flyway("28").migrate().migrationsExecuted).isZero();
        assertThat(flyway("28").info().current().getVersion().getVersion()).isEqualTo("28");
        assertThat(counts().get("orders")).isEqualTo(2);
        // And from nothing at all, which is what a fresh deployment does.
        flyway("28").clean();
        assertThat(flyway("28").migrate().targetSchemaVersion).isEqualTo("28");
        assertThat(jdbc.queryForObject("select count(*) from receipts", Integer.class)).isZero();
    }

    private void migrateToTheVersionBeforeTheReceiptStep() {
        migrateToTheVersionBeforeTheRefundStep();
        seedTheRefundEraAtV26();
        assertThat(flyway("27").migrate().migrationsExecuted).isEqualTo(1);
    }

    // --------------------------------------------------- V28 to V29: kitchen stations and the category routing

    @Test
    void theStationStepAddsItsTableAndColumnWithoutTouchingAnythingThatWasAlreadyThere() {
        migrateToTheVersionBeforeTheStationStep();
        Map<String, Integer> before = counts();

        assertThat(flyway("29").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForObject("select version from flyway_schema_history order by installed_rank desc "
                + "limit 1", String.class)).isEqualTo("29");
        assertThat(jdbc.queryForObject("select count(*) from categories where station_id is not null",
                Integer.class)).as("no existing category is assigned to anything").isZero();
        assertThat(jdbc.queryForObject("select count(*) from kitchen_stations", Integer.class))
                .as("no station is invented for a restaurant that never asked for one").isZero();
        // The one column the step adds is nullable, which is what makes it metadata only on a populated table.
        assertThat(jdbc.queryForObject("""
                select is_nullable from information_schema.columns
                where table_name = 'categories' and column_name = 'station_id'
                """, String.class)).isEqualTo("YES");
        // Validated by the step itself, so the key is enforced and not merely declared.
        assertThat(jdbc.queryForObject("select convalidated from pg_constraint "
                + "where conname = 'categories_station_fk'", Boolean.class)).isTrue();
    }

    @Test
    void everyTicketOfARestaurantThatWasAlreadyTradingStillReadsBackOnTheDefaultStation() {
        migrateToTheVersionBeforeTheStationStep();
        List<Map<String, Object>> linesBefore = kitchenLines();

        flyway("29").migrate();

        assertThat(kitchenLines()).as("the board reads the same orders and the same lines as before")
                .isEqualTo(linesBefore);
        assertThat(jdbc.queryForList("""
                select s.id as station_id
                  from order_items oi
                  join products p on p.restaurant_id = oi.restaurant_id and p.id = oi.product_id
                  join categories c on c.restaurant_id = p.restaurant_id and c.id = p.category_id
                  join kitchen_stations s on s.restaurant_id = c.restaurant_id and s.id = c.station_id
                   and s.deleted_at is null
                 where oi.restaurant_id = ?
                """, restaurantId)).as("every line resolves to no station, which is the default ticket").isEmpty();
    }

    @Test
    void theStationTableArrivesEmptyTenantOwnedAndEnforcingItsOwnRules() {
        migrateToTheVersionBeforeTheStationStep();
        flyway("29").migrate();

        assertThat(insertStation(UUID.randomUUID(), restaurantId, "Bar", 0)).isEqualTo(1);
        assertThatThrownBy(() -> insertStation(UUID.randomUUID(), restaurantId, "  bar ", 1))
                .as("one live station per name, ignoring case and surrounding spaces")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertStation(UUID.randomUUID(), restaurantId, "   ", 1))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertStation(UUID.randomUUID(), restaurantId, "Grill", 10_001))
                .isInstanceOf(DataIntegrityViolationException.class);

        // A removed station frees its name again, which is why the unique index is partial.
        jdbc.update("update kitchen_stations set deleted_at = now() where name = 'Bar'");
        assertThat(insertStation(UUID.randomUUID(), restaurantId, "Bar", 1)).isEqualTo(1);

        // A tenant that owns nothing else, so the delete shows the stations' own cascade and nothing else's.
        UUID bare = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-bare', 'Casa Bare', true)",
                bare);
        insertStation(UUID.randomUUID(), bare, "Bar", 0);
        jdbc.update("delete from restaurants where id = ?", bare);
        assertThat(jdbc.queryForObject("select count(*) from kitchen_stations where restaurant_id = ?",
                Integer.class, bare)).as("a station belongs to its restaurant and goes with it").isZero();
        assertThat(jdbc.queryForObject("select count(*) from kitchen_stations", Integer.class))
                .as("the other restaurant's rows are untouched").isEqualTo(2);
    }

    @Test
    void aCategoryCanNeverBeRoutedToAnotherRestaurantsStation() {
        migrateToTheVersionBeforeTheStationStep();
        flyway("29").migrate();
        UUID other = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-azul', 'Casa Azul', true)",
                other);
        UUID foreignStation = UUID.randomUUID();
        insertStation(foreignStation, other, "Bar", 0);
        UUID ownStation = UUID.randomUUID();
        insertStation(ownStation, restaurantId, "Bar", 0);

        assertThat(jdbc.update("update categories set station_id = ? where restaurant_id = ?", ownStation,
                restaurantId)).as("the restaurant's own station is accepted").isPositive();
        assertThatThrownBy(() -> jdbc.update("update categories set station_id = ? where restaurant_id = ?",
                foreignStation, restaurantId))
                .as("another restaurant's station is not representable")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("update categories set station_id = null where restaurant_id = ?", restaurantId))
                .as("the default station is always available").isPositive();
    }

    @Test
    void theStationStepIsRepeatableOnAnAlreadyMigratedDatabase() {
        migrateToTheVersionBeforeTheStationStep();
        flyway("29").migrate();

        assertThat(flyway("29").migrate().migrationsExecuted).isZero();
        assertThat(flyway("29").info().current().getVersion().getVersion()).isEqualTo("29");
        assertThat(counts().get("orders")).isEqualTo(2);
        assertThat(counts().get("categories")).isEqualTo(2);
        // And from nothing at all, which is what a fresh deployment does.
        flyway("29").clean();
        assertThat(flyway("29").migrate().targetSchemaVersion).isEqualTo("29");
        assertThat(jdbc.queryForObject("select count(*) from kitchen_stations", Integer.class)).isZero();
    }

    private void migrateToTheVersionBeforeTheStationStep() {
        migrateToTheVersionBeforeTheReceiptStep();
        seedTheReceiptEraAtV27();
        assertThat(flyway("28").migrate().migrationsExecuted).isEqualTo(1);
    }

    // ------------------------------------------------------------- V29 to V30: the reporting index on payments

    @Test
    void theReportingStepAddsOneIndexAndChangesNoRowNoColumnAndNoRule() {
        migrateToTheVersionBeforeTheReportingStep();
        Map<String, Integer> before = counts();
        List<Map<String, Object>> paymentsBefore = jdbc.queryForList(
                "select id, status, amount_centavos, paid_at from payments order by id");
        int constraintsBefore = jdbc.queryForObject("select count(*) from pg_constraint c "
                + "join pg_class t on t.oid = c.conrelid where t.relname = 'payments'", Integer.class);

        assertThat(flyway("30").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForList("select id, status, amount_centavos, paid_at from payments order by id"))
                .as("every payment a restaurant had already taken reads back exactly as it was")
                .isEqualTo(paymentsBefore);
        assertThat(jdbc.queryForObject("select count(*) from pg_constraint c "
                + "join pg_class t on t.oid = c.conrelid where t.relname = 'payments'", Integer.class))
                .as("no rule was added, replaced or dropped").isEqualTo(constraintsBefore);
        assertThat(jdbc.queryForObject("select version from flyway_schema_history order by installed_rank desc "
                + "limit 1", String.class)).isEqualTo("30");
    }

    @Test
    void theIndexIsPartialSoItHoldsOnlyTheRowsAReportReads() {
        migrateToTheVersionBeforeTheReportingStep();
        flyway("30").migrate();

        String definition = jdbc.queryForObject(
                "select indexdef from pg_indexes where indexname = 'payments_restaurant_paid_at_idx'", String.class);
        assertThat(definition).contains("restaurant_id", "paid_at")
                .as("a checkout writes CREATING or PENDING and must not pay for this index")
                .contains("WHERE").contains("'PAID'");
        assertThat(jdbc.queryForObject("select indisvalid from pg_index i join pg_class c on c.oid = i.indexrelid "
                + "where c.relname = 'payments_restaurant_paid_at_idx'", Boolean.class)).isTrue();
    }

    @Test
    void theReportingStepIsRepeatableOnAnAlreadyMigratedDatabase() {
        migrateToTheVersionBeforeTheReportingStep();
        flyway("30").migrate();

        assertThat(flyway("30").migrate().migrationsExecuted).isZero();
        assertThat(flyway("30").info().current().getVersion().getVersion()).isEqualTo("30");
        assertThat(counts().get("payments")).isPositive();
        // And from nothing at all, which is what a fresh deployment does.
        flyway("30").clean();
        assertThat(flyway("30").migrate().targetSchemaVersion).isEqualTo("30");
        assertThat(jdbc.queryForObject("select count(*) from pg_indexes "
                + "where indexname = 'payments_restaurant_paid_at_idx'", Integer.class)).isEqualTo(1);
    }

    private void migrateToTheVersionBeforeTheReportingStep() {
        migrateToTheVersionBeforeTheStationStep();
        assertThat(flyway("29").migrate().migrationsExecuted).isEqualTo(1);
    }

    // ------------------------------------------------------- V30 to V31: product stock and the sold-out state

    @Test
    void theStockStepAddsItsTwoColumnsWithoutTouchingAnyProductThatWasAlreadyOnAMenu() {
        migrateToTheVersionBeforeTheStockStep();
        Map<String, Integer> before = counts();
        List<Map<String, Object>> productsBefore = jdbc.queryForList(
                "select id, name, price_centavos, available, deleted_at from products order by id");

        assertThat(flyway("31").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForList("select id, name, price_centavos, available, deleted_at from products "
                + "order by id"))
                .as("every product a restaurant was already selling reads back exactly as it was")
                .isEqualTo(productsBefore);
        assertThat(jdbc.queryForObject("select version from flyway_schema_history order by installed_rank desc "
                + "limit 1", String.class)).isEqualTo("31");
        // Null, not zero: a zero default would have marked every dish on every existing menu sold out.
        assertThat(jdbc.queryForObject("select count(*) from products where stock_quantity is not null",
                Integer.class)).as("no existing product starts counting anything").isZero();
        assertThat(jdbc.queryForObject("select count(*) from products where low_stock_threshold is not null",
                Integer.class)).isZero();
        // Both columns nullable with no default, which is what makes the step metadata only on a populated table.
        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.columns
                where table_name = 'products' and column_name in ('stock_quantity', 'low_stock_threshold')
                  and is_nullable = 'YES' and column_default is null and data_type = 'integer'
                """, Integer.class)).isEqualTo(2);
    }

    @Test
    void theNewStockRulesAreEnforcedByTheDatabaseItselfFromTheFirstMoment() {
        migrateToTheVersionBeforeTheStockStep();
        flyway("31").migrate();
        UUID productId = jdbc.queryForObject("select id from products limit 1", UUID.class);

        assertThat(jdbc.update("update products set stock_quantity = 0 where id = ?", productId))
                .as("zero is a real value: it is what sold out means").isEqualTo(1);
        assertThat(jdbc.update("update products set stock_quantity = 5, low_stock_threshold = 2 where id = ?",
                productId)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("update products set stock_quantity = -1 where id = ?", productId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update products set stock_quantity = 100000 where id = ?", productId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update products set stock_quantity = null, "
                + "low_stock_threshold = 2 where id = ?", productId))
                .as("a warning level for a count nobody keeps is a half-written state")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("update products set stock_quantity = null, low_stock_threshold = null where id = ?",
                productId)).as("tracking can always be switched off again").isEqualTo(1);

        // Validated by the step itself, so the three rules are enforced and not merely declared.
        assertThat(jdbc.queryForList("select convalidated from pg_constraint where conname in "
                + "('products_stock_quantity_valid', 'products_low_stock_threshold_valid', "
                + "'products_low_stock_needs_tracking')", Boolean.class)).containsOnly(true);
    }

    @Test
    void theStockIndexIsPartialSoAnUntrackedProductCostsNothingToKeep() {
        migrateToTheVersionBeforeTheStockStep();
        flyway("31").migrate();

        String definition = jdbc.queryForObject("select indexdef from pg_indexes "
                + "where indexname = 'products_restaurant_tracked_stock_idx'", String.class);
        assertThat(definition).contains("restaurant_id", "stock_quantity")
                .contains("WHERE").contains("stock_quantity IS NOT NULL").contains("deleted_at IS NULL");
        assertThat(jdbc.queryForObject("select indisvalid from pg_index i join pg_class c on c.oid = i.indexrelid "
                + "where c.relname = 'products_restaurant_tracked_stock_idx'", Boolean.class)).isTrue();
    }

    @Test
    void theStockStepIsRepeatableOnAnAlreadyMigratedDatabase() {
        migrateToTheVersionBeforeTheStockStep();
        flyway("31").migrate();

        assertThat(flyway("31").migrate().migrationsExecuted).isZero();
        assertThat(flyway("31").info().current().getVersion().getVersion()).isEqualTo("31");
        assertThat(counts().get("products")).isPositive();
        assertThat(counts().get("orders")).isEqualTo(2);
        // And from nothing at all, which is what a fresh deployment does.
        flyway("31").clean();
        assertThat(flyway("31").migrate().targetSchemaVersion).isEqualTo("31");
        assertThat(jdbc.queryForObject("select count(*) from pg_indexes "
                + "where indexname = 'products_restaurant_tracked_stock_idx'", Integer.class)).isEqualTo(1);
    }

    private void migrateToTheVersionBeforeTheStockStep() {
        migrateToTheVersionBeforeTheReportingStep();
        assertThat(flyway("30").migrate().migrationsExecuted).isEqualTo(1);
    }

    // ------------------------------------------------------------- V31 to V32: the dine-in service charge

    @Test
    void theServiceChargeStepLeavesEveryRestaurantOrderReceiptAndRefundChargingNothing() {
        migrateToTheVersionBeforeTheServiceChargeStep();
        Map<String, Integer> before = counts();
        List<Map<String, Object>> ordersBefore = jdbc.queryForList(
                "select id, order_number, total_centavos, status from orders order by id");
        List<Map<String, Object>> receiptsBefore = jdbc.queryForList(
                "select id, receipt_number, total_due_centavos, vatable_sales_centavos from receipts order by id");

        assertThat(flyway("32").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForList("select id, order_number, total_centavos, status from orders order by id"))
                .as("every order a restaurant had already taken reads back exactly as it was")
                .isEqualTo(ordersBefore);
        assertThat(jdbc.queryForList("select id, receipt_number, total_due_centavos, vatable_sales_centavos "
                + "from receipts order by id"))
                .as("every receipt already issued still states the same amounts").isEqualTo(receiptsBefore);
        // Zero, which is "this restaurant charges none": a populated database reads as it did yesterday.
        assertThat(jdbc.queryForObject("select count(*) from restaurants where service_charge_rate_bp <> 0",
                Integer.class)).as("no existing restaurant starts charging a service charge").isZero();
        assertThat(jdbc.queryForObject("select count(*) from orders "
                + "where service_charge_rate_bp <> 0 or service_charge_centavos <> 0", Integer.class))
                .as("every existing order keeps a zero service charge").isZero();
        assertThat(jdbc.queryForObject("select count(*) from receipts where service_charge_centavos <> 0",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from order_refunds where service_charge_centavos <> 0",
                Integer.class)).isZero();
        // NOT NULL with a constant default, which is a catalogue-only change: no row is rewritten.
        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.columns
                where (table_name, column_name) in (
                        ('restaurants', 'service_charge_rate_bp'),
                        ('orders', 'service_charge_rate_bp'),
                        ('orders', 'service_charge_centavos'),
                        ('receipts', 'service_charge_centavos'),
                        ('order_refunds', 'service_charge_centavos'))
                  and is_nullable = 'NO' and column_default = '0'
                """, Integer.class)).isEqualTo(5);
    }

    @Test
    void theNewServiceChargeRulesAreEnforcedByTheDatabaseItselfFromTheFirstMoment() {
        migrateToTheVersionBeforeTheServiceChargeStep();
        flyway("32").migrate();
        UUID orderId = jdbc.queryForObject("select id from orders order by id limit 1", UUID.class);

        assertThat(jdbc.update("update restaurants set service_charge_rate_bp = 1000 where id = ?", restaurantId))
                .as("ten percent is the rate Philippine restaurants charge").isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("update restaurants set service_charge_rate_bp = 2001 where id = ?",
                restaurantId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update restaurants set service_charge_rate_bp = -1 where id = ?",
                restaurantId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update orders set service_charge_centavos = 100 where id = ?",
                orderId)).as("a charge without a rate behind it is a half-written order")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("update orders set service_charge_rate_bp = 1000, service_charge_centavos = 100 "
                + "where id = ?", orderId)).isEqualTo(1);
        assertThat(jdbc.update("update orders set service_charge_centavos = 0 where id = ?", orderId))
                .as("a fully discounted order is a legitimate zero under a live rate").isEqualTo(1);

        assertThat(jdbc.queryForList("select convalidated from pg_constraint where conname in "
                + "('restaurants_service_charge_rate_valid', 'orders_service_charge_rate_valid', "
                + "'orders_service_charge_centavos_valid', 'orders_service_charge_needs_a_rate', "
                + "'receipts_service_charge_centavos_valid', 'order_refunds_service_charge_centavos_valid', "
                + "'order_refunds_components_reconcile')", Boolean.class)).hasSize(7).containsOnly(true);
    }

    @Test
    void aRefundThatWasAlreadyPaidBackStillProvesOutAgainstTheReplacedReconciliation() {
        migrateToTheVersionBeforeTheServiceChargeStep();
        List<Map<String, Object>> refundsBefore = jdbc.queryForList("select id, amount_centavos, gross_centavos, "
                + "merchant_discount_centavos, vat_exempt_centavos, statutory_discount_centavos "
                + "from order_refunds order by id");

        flyway("32").migrate();

        assertThat(jdbc.queryForList("select id, amount_centavos, gross_centavos, merchant_discount_centavos, "
                + "vat_exempt_centavos, statutory_discount_centavos from order_refunds order by id"))
                .as("the identity gained a term that is zero on every row already there")
                .isEqualTo(refundsBefore);
        // The replacement accepts exactly the rows the old check did, and the new term has to balance.
        UUID refundId = jdbc.queryForObject("select id from order_refunds order by id limit 1", UUID.class);
        if (refundId != null) {
            assertThatThrownBy(() -> jdbc.update("update order_refunds set service_charge_centavos = 100 "
                    + "where id = ?", refundId))
                    .as("a service charge going back has to be part of the amount going back")
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    void theServiceChargeStepIsRepeatableOnAnAlreadyMigratedDatabase() {
        migrateToTheVersionBeforeTheServiceChargeStep();
        flyway("32").migrate();

        assertThat(flyway("32").migrate().migrationsExecuted).isZero();
        assertThat(flyway("32").info().current().getVersion().getVersion()).isEqualTo("32");
        assertThat(counts().get("orders")).isEqualTo(2);
        // And from nothing at all, which is what a fresh deployment does.
        flyway("32").clean();
        assertThat(flyway("32").migrate().targetSchemaVersion).isEqualTo("32");
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name = "
                + "'orders' and column_name = 'service_charge_centavos'", Integer.class)).isEqualTo(1);
    }

    private void migrateToTheVersionBeforeTheServiceChargeStep() {
        migrateToTheVersionBeforeTheStockStep();
        assertThat(flyway("31").migrate().migrationsExecuted).isEqualTo(1);
    }

    // ------------------------------------------------- V32 to V33: the table tab, order rounds and the split

    @Test
    void theTabStepLeavesEveryRestaurantOnPayPerOrderAndEveryOrderAndPaymentWithNoTab() {
        migrateToTheVersionBeforeTheTabStep();
        Map<String, Integer> before = counts();
        List<Map<String, Object>> ordersBefore = jdbc.queryForList(
                "select id, order_number, total_centavos, status from orders order by id");
        List<Map<String, Object>> paymentsBefore = jdbc.queryForList(
                "select id, order_id, status, amount_centavos from payments order by id");
        List<Map<String, Object>> refundsBefore = jdbc.queryForList(
                "select id, order_id, payment_id, amount_centavos, status from order_refunds order by id");

        assertThat(flyway("33").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForObject("select version from flyway_schema_history order by installed_rank desc "
                + "limit 1", String.class)).isEqualTo("33");
        assertThat(jdbc.queryForList("select id, order_number, total_centavos, status from orders order by id"))
                .as("every order a restaurant had already taken reads back exactly as it was")
                .isEqualTo(ordersBefore);
        assertThat(jdbc.queryForList("select id, order_id, status, amount_centavos from payments order by id"))
                .as("every payment still names the order it was taken for").isEqualTo(paymentsBefore);
        assertThat(jdbc.queryForList("select id, order_id, payment_id, amount_centavos, status from order_refunds "
                + "order by id")).as("every refund still names its order and its payment").isEqualTo(refundsBefore);
        // PAY_PER_ORDER is "this restaurant behaves exactly as it did yesterday", which is the whole default.
        assertThat(jdbc.queryForObject("select count(*) from restaurants where ordering_mode <> 'PAY_PER_ORDER'",
                Integer.class)).as("no existing restaurant starts running table tabs").isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.columns
                where table_name = 'restaurants' and column_name = 'ordering_mode'
                  and is_nullable = 'NO' and column_default = '''PAY_PER_ORDER''::character varying'
                """, Integer.class)).as("NOT NULL with a constant default rewrites no row").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from orders where tab_id is not null "
                + "or tab_round_sequence is not null", Integer.class))
                .as("no existing order becomes a round of anything").isZero();
        assertThat(jdbc.queryForObject("select count(*) from payments where tab_id is not null "
                + "or tab_share_id is not null", Integer.class)).isZero();
        for (String table : List.of("tabs", "tab_splits", "tab_shares", "tab_share_items", "tab_staff_actions",
                "restaurant_daily_tab_counters")) {
            assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class))
                    .as("%s arrives empty", table).isZero();
        }
        // The claim, the calculation, the selection and the refund of a restaurant that was already trading all
        // still name their order and no share.
        assertThat(jdbc.queryForObject("select status from statutory_claims", String.class)).isEqualTo("VERIFIED");
        assertThat(jdbc.queryForObject("select count(*) from statutory_claims where order_id is null "
                + "or tab_share_id is not null", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from calculation_snapshots where order_id is null "
                + "or tab_share_id is not null", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from order_refunds where tab_share_id is not null",
                Integer.class)).isZero();
    }

    @Test
    void theAuditTrailOfEveryOrderIsByteForByteUnalteredAndStillAppendOnly() {
        migrateToTheVersionBeforeTheTabStep();
        List<Map<String, Object>> actionsBefore = jdbc.queryForList("select * from order_staff_actions order by id");

        flyway("33").migrate();

        assertThat(jdbc.queryForList("select * from order_staff_actions order by id"))
                .as("a tab act has its own table, so the order audit trail is not touched at all")
                .isEqualTo(actionsBefore);
        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.columns
                where table_name = 'order_staff_actions' and column_name = 'order_id' and is_nullable = 'NO'
                """, Integer.class)).as("order_staff_actions.order_id stays NOT NULL").isEqualTo(1);
    }

    @Test
    void theOnePaymentPerOrderRuleSurvivesAsAPartialIndexAndASubjectIsStillCompulsory() {
        migrateToTheVersionBeforeTheTabStep();
        flyway("33").migrate();
        UUID orderId = jdbc.queryForObject("select order_id from payments order by id limit 1", UUID.class);

        // The constraint became a partial index that accepts exactly the rows it did, so a second payment for one
        // order is still unrepresentable.
        assertThatThrownBy(() -> jdbc.update("""
                insert into payments (id, restaurant_id, order_id, provider, environment, status, amount_centavos)
                values (?, ?, ?, 'PAYMONGO', 'TEST', 'CREATING', 1000)
                """, UUID.randomUUID(), restaurantId, orderId))
                .as("one payment per order, still").isInstanceOf(DataIntegrityViolationException.class);
        // And a payment that names no subject at all, which the old NOT NULL used to refuse, is refused by the
        // check that replaced it.
        assertThatThrownBy(() -> jdbc.update("""
                insert into payments (id, restaurant_id, provider, environment, status, amount_centavos)
                values (?, ?, 'PAYMONGO', 'TEST', 'CREATING', 1000)
                """, UUID.randomUUID(), restaurantId))
                .as("money is paid against an order or a share, never against neither")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'payments'", String.class))
                .contains("payments_restaurant_order_key", "payments_restaurant_share_key");
        assertThat(jdbc.queryForObject("select indexdef from pg_indexes "
                + "where indexname = 'payments_restaurant_order_key'", String.class))
                .contains("WHERE").contains("order_id IS NOT NULL");
    }

    @Test
    void theNewTabRulesAreEnforcedByTheDatabaseItselfFromTheFirstMoment() {
        migrateToTheVersionBeforeTheTabStep();
        flyway("33").migrate();
        UUID tableId = jdbc.queryForObject("select id from dining_tables order by id limit 1", UUID.class);
        UUID tabId = insertTab(tableId, 1, 100_000L);

        // One live tab per table: the second opening finds the first instead of making a second bill.
        assertThatThrownBy(() -> insertTab(tableId, 2, 0L))
                .as("a table cannot have two bills at once").isInstanceOf(DataIntegrityViolationException.class);
        // No overpayment, as a fact of the database.
        assertThatThrownBy(() -> jdbc.update("update tabs set paid_centavos = amount_due_centavos + 1 where id = ?",
                tabId)).isInstanceOf(DataIntegrityViolationException.class);
        // A tab that is not closed never says why it closed, and a closed one always does.
        assertThatThrownBy(() -> jdbc.update("update tabs set closed_reason = 'WALKOUT' where id = ?", tabId))
                .isInstanceOf(DataIntegrityViolationException.class);

        UUID splitId = insertSplit(tabId, "EVEN", 2, 100_000L);
        // The shares of a live plan sum to it, checked when the transaction that wrote them commits.
        assertThatThrownBy(() -> insertShare(tabId, splitId, 0, "1-S1", 40_000L))
                .as("a plan whose shares do not add up is not a bill anyone can pay")
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.execute("""
                insert into tab_shares (id, restaurant_id, tab_id, split_id, share_index, label, status,
                    payment_reference, payable_centavos, service_charge_centavos, amount_due_centavos)
                values ('%1$s', '%3$s', '%4$s', '%5$s', 0, 'Share 1 of 2', 'PLANNED', '1-S1', 50000, 0, 50000),
                       ('%2$s', '%3$s', '%4$s', '%5$s', 1, 'Share 2 of 2', 'PLANNED', '1-S2', 50000, 0, 50000);
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), restaurantId, tabId, splitId));
        assertThat(jdbc.queryForObject("select count(*) from tab_shares where split_id = ?", Integer.class, splitId))
                .isEqualTo(2);

        // A share's amount is its payable plus its service charge, and nothing else.
        assertThatThrownBy(() -> jdbc.update("update tab_shares set service_charge_centavos = 100 "
                + "where payment_reference = '1-S1'"))
                .isInstanceOf(DataIntegrityViolationException.class);
        // A paid share always carries the calculation its receipt is printed from, and that snapshot names the
        // share rather than an order: one subject, which is the new fact every money reader depends on.
        assertThatThrownBy(() -> jdbc.update("update tab_shares set status = 'PAID', paid_at = now() "
                + "where payment_reference = '1-S1'"))
                .as("a paid share with no stored calculation could not be receipted honestly")
                .isInstanceOf(DataIntegrityViolationException.class);
        // The paid share, its calculation and the tab total that must agree with it are written together, and the
        // tab's paid total is the sum of its paid shares rather than a counter anyone increments.
        UUID shareSnapshotId = UUID.randomUUID();
        UUID shareId = jdbc.queryForObject("select id from tab_shares where payment_reference = '1-S1'",
                UUID.class);
        jdbc.execute("""
                insert into calculation_snapshots (id, restaurant_id, tab_share_id, calculation_version,
                    policy_version, provisional, gross_centavos, merchant_discount_centavos,
                    eligible_gross_centavos, eligible_base_centavos, vat_exempt_centavos, discount_centavos,
                    non_eligible_centavos, payable_centavos, created_at)
                values ('%1$s', '%2$s', '%3$s', 'QUICKDISH_CALCULATION_3.0', 'PH_STATUTORY_DISCOUNT_1.0', false,
                        50000, 0, 0, 0, 0, 0, 50000, 50000, now());
                update tab_shares set status = 'PAID', paid_at = now(), calculation_snapshot_id = '%1$s'
                 where id = '%3$s';
                update tabs set paid_centavos = 50000 where id = '%4$s';
                """.formatted(shareSnapshotId, restaurantId, shareId, tabId));
        assertThat(jdbc.queryForObject("select paid_centavos from tabs where id = ?", Long.class, tabId))
                .isEqualTo(50_000L);
        assertThatThrownBy(() -> jdbc.update("update tabs set paid_centavos = 100000 where id = ?", tabId))
                .as("a tab cannot claim money no share of it has been paid")
                .isInstanceOf(DataIntegrityViolationException.class);
        // PAID is terminal: refunds are money, not a status.
        assertThatThrownBy(() -> jdbc.update("update tab_shares set status = 'VOID', paid_at = null, "
                + "voided_at = now() where payment_reference = '1-S1'"))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(jdbc.queryForList("select convalidated from pg_constraint where conname in "
                + "('restaurants_ordering_mode_valid', 'orders_tab_pair', 'payments_one_subject', "
                + "'calculation_snapshots_one_subject', 'statutory_claims_one_subject', 'receipts_one_subject', "
                + "'order_discount_selections_one_subject', 'order_refunds_has_a_subject', "
                + "'order_refunds_lines_name_a_round')", Boolean.class)).hasSize(9).containsOnly(true);
    }

    @Test
    void theTabStepIsRepeatableOnAnAlreadyMigratedDatabase() {
        migrateToTheVersionBeforeTheTabStep();
        flyway("33").migrate();

        assertThat(flyway("33").migrate().migrationsExecuted).isZero();
        assertThat(flyway("33").info().current().getVersion().getVersion()).isEqualTo("33");
        assertThat(counts().get("orders")).isEqualTo(2);
        assertThat(counts().get("payments")).isEqualTo(2);
        // And from nothing at all, which is what a fresh deployment does.
        flyway("33").clean();
        assertThat(flyway("33").migrate().targetSchemaVersion).isEqualTo("33");
        assertThat(jdbc.queryForObject("select count(*) from tabs", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from pg_indexes "
                + "where indexname = 'payments_restaurant_share_key'", Integer.class)).isEqualTo(1);
    }

    private void migrateToTheVersionBeforeTheTabStep() {
        migrateToTheVersionBeforeTheServiceChargeStep();
        assertThat(flyway("32").migrate().migrationsExecuted).isEqualTo(1);
    }

    /** One tab of a table, with the sealed-token material the schema insists on. */
    private UUID insertTab(UUID tableId, int number, long amountDue) {
        UUID id = UUID.randomUUID();
        byte[] hash = new byte[32];
        Arrays.fill(hash, (byte) number);
        byte[] nonce = new byte[12];
        Arrays.fill(nonce, (byte) 5);
        // The cipher seals the 32-character token text, so a sealed tab token is 32 bytes plus the 16-byte GCM
        // tag, in the same way an order's 43 characters are stored as 59.
        byte[] ciphertext = new byte[48];
        Arrays.fill(ciphertext, (byte) 6);
        jdbc.update("""
                insert into tabs (id, restaurant_id, public_id, table_id, table_label, restaurant_name,
                    business_date, tab_number, status, amount_due_centavos, access_token_hash,
                    access_token_key_version, access_token_nonce, access_token_ciphertext)
                values (?, ?, ?, ?, 'Table 7', 'Casa Verde', current_date, ?, 'OPEN', ?, ?, 1, ?, ?)
                """, id, restaurantId, UUID.randomUUID(), tableId, number, amountDue, hash, nonce, ciphertext);
        return id;
    }

    /** One live split plan of a tab. */
    private UUID insertSplit(UUID tabId, String mode, int shareCount, long amountDue) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into tab_splits (id, restaurant_id, tab_id, mode, share_count, amount_due_centavos, "
                + "client_request_id) values (?, ?, ?, ?, ?, ?, ?)", id, restaurantId, tabId, mode, shareCount,
                amountDue, UUID.randomUUID());
        return id;
    }

    /** One share of a plan, which the deferred reconciliation then has an opinion about. */
    private int insertShare(UUID tabId, UUID splitId, int index, String reference, long amountDue) {
        return jdbc.update("""
                insert into tab_shares (id, restaurant_id, tab_id, split_id, share_index, label, status,
                    payment_reference, payable_centavos, service_charge_centavos, amount_due_centavos)
                values (?, ?, ?, ?, ?, ?, 'PLANNED', ?, ?, 0, ?)
                """, UUID.randomUUID(), restaurantId, tabId, splitId, index, "Share " + (index + 1), reference,
                amountDue, amountDue);
    }

    /** One station of a restaurant, used to probe the new table's own rules. */
    private int insertStation(UUID id, UUID restaurant, String name, int position) {
        return jdbc.update("insert into kitchen_stations (id, restaurant_id, name, display_position) "
                + "values (?, ?, ?, ?)", id, restaurant, name, position);
    }

    /** Every line the kitchen board reads, so the step can be shown to change none of them. */
    private List<Map<String, Object>> kitchenLines() {
        return jdbc.queryForList("""
                select oi.order_id, oi.position, oi.product_name, oi.quantity, oi.note
                  from order_items oi
                 where oi.restaurant_id = ?
                 order by oi.order_id, oi.position
                """, restaurantId);
    }

    /**
     * What a restaurant looks like the moment before the receipt step: on top of the refund era, the first order
     * carries a verified Senior claim and a refund that already went back, with the payment counters that prove
     * it. Those are exactly the rows a receipt is rendered from, so the step has to leave every one of them alone.
     */
    private void seedTheReceiptEraAtV27() {
        UUID orderId = jdbc.queryForObject("select id from orders order by created_at limit 1", UUID.class);
        UUID paymentId = jdbc.queryForObject("select id from payments where order_id = ?", UUID.class, orderId);
        UUID actorId = jdbc.queryForObject("select id from staff_users where email = 'owner@casa.test'",
                UUID.class);
        byte[] nonce = new byte[12];
        Arrays.fill(nonce, (byte) 3);
        byte[] ciphertext = new byte[32];
        Arrays.fill(ciphertext, (byte) 4);
        jdbc.update("""
                insert into statutory_claims (id, restaurant_id, order_id, claim_type, status, id_type,
                    id_reference_masked, customer_name_key_version, customer_name_nonce, customer_name_ciphertext,
                    id_reference_key_version, id_reference_nonce, id_reference_ciphertext, submitted_at,
                    decided_at, decided_by)
                values (?, ?, ?, 'SENIOR_CITIZEN', 'VERIFIED', 'SENIOR_CITIZEN_ID', '****-1234', 1, ?, ?, 1, ?, ?,
                        now() - interval '1 hour', now() - interval '55 minutes', ?)
                """, UUID.randomUUID(), restaurantId, orderId, nonce, ciphertext, nonce, ciphertext, actorId);

        // The refund, its remainder calculation and the payment counters are one statement on purpose: the two
        // reconciliation triggers V27 installs are deferred to the end of the transaction, so a refund row and the
        // payment totals that must agree with it can only be seeded together.
        jdbc.execute("""
                insert into calculation_snapshots (id, restaurant_id, order_id, calculation_version,
                    policy_version, provisional, kind, gross_centavos, merchant_discount_centavos,
                    eligible_gross_centavos, eligible_base_centavos, vat_exempt_centavos, discount_centavos,
                    non_eligible_centavos, payable_centavos, created_at)
                values ('%1$s', '%2$s', '%3$s', 'QUICKDISH_CALCULATION_3.0', 'PH_STATUTORY_DISCOUNT_1.0', false,
                        'REFUND_REMAINDER', 1000, 0, 0, 0, 0, 0, 1000, 1000, now());
                insert into order_refunds (id, restaurant_id, order_id, payment_id, resulting_snapshot_id, kind,
                    status, amount_centavos, gross_centavos, merchant_discount_centavos, vat_exempt_centavos,
                    statutory_discount_centavos, reason_code, actor_id, client_request_id, provider, environment,
                    provider_refund_id, provider_reason, requested_at, settled_at)
                values ('%4$s', '%2$s', '%3$s', '%5$s', '%1$s', 'AMOUNT', 'SUCCEEDED', 1000, 1000, 0, 0, 0,
                        'CUSTOMER_CANCELLED', '%6$s', '%7$s', 'PAYMONGO', 'TEST', 'rf_BeforeTheReceiptStep1',
                        'requested_by_customer', now() - interval '30 minutes', now() - interval '29 minutes');
                update payments set refunded_centavos = 1000 where id = '%5$s';
                """.formatted(UUID.randomUUID(), restaurantId, orderId, UUID.randomUUID(), paymentId, actorId,
                UUID.randomUUID()));
    }

    /** One issued receipt of an order, with an amount block that reconciles to what the order was charged. */
    private int insertReceipt(UUID id, UUID orderId, long sequence, String number, long vatableSales,
            long vatAmount, long statutoryDiscount) {
        long totalDue = vatableSales + vatAmount - statutoryDiscount;
        return jdbc.update("""
                insert into receipts (id, restaurant_id, order_id, calculation_snapshot_id, sequence_number,
                    receipt_number, official, vat_registration, registered_name, trade_name, payment_method,
                    gross_centavos, merchant_discount_centavos, vatable_sales_centavos, vat_amount_centavos,
                    vat_exempt_sales_centavos, zero_rated_sales_centavos, non_vat_sales_centavos,
                    statutory_discount_centavos, total_due_centavos)
                select ?, restaurant_id, id, frozen_calculation_snapshot_id, ?, ?, false, 'VAT_REGISTERED',
                    'Casa Verde', 'Casa Verde', 'card', 31000, 0, ?, ?, 0, 0, 0, ?, ?
                  from orders where id = ?
                """, id, sequence, number, vatableSales, vatAmount, statutoryDiscount, totalDue, orderId);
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
                                                 percentage_basis_points, starts_at, ends_at, published_at)
                values (?, ?, ?, 1, 'Merienda 20', 'PERCENTAGE', 'AUTOMATIC', 'COMPATIBLE', 100, 2000,
                        now() - interval '2 days', now() + interval '2 days', now() - interval '2 days')
                """, UUID.randomUUID(), restaurantId, promotionId);
        // The campaign's counters as a published campaign carries them. Its reservations are left out on purpose:
        // one needs an application whose adjustments reconcile with order_items, which is immutable once written,
        // and PromotionRefundReversalIT proves the counter moves against real rows instead.
        jdbc.update("insert into promotion_usage_counters (restaurant_id, promotion_id) values (?, ?)",
                restaurantId, promotionId);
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

    // ------------------------------------------------- V33 to V34: the four roles, the grant and the trail

    @Test
    void theRolesStepKeepsEveryExistingMemberAndTheirAccessExactlyAsItWas() {
        migrateToTheVersionBeforeTheRolesStep();
        Map<String, Integer> before = counts();
        List<String> rolesBefore = jdbc.queryForList("select array_to_string(roles, ',') from staff_users "
                + "order by email", String.class);

        assertThat(flyway("34").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).as("nobody is lost and nothing else is touched").isEqualTo(before);
        assertThat(jdbc.queryForList("select array_to_string(roles, ',') from staff_users order by email",
                String.class)).as("no role is added, removed or renamed for anyone").isEqualTo(rolesBefore);
        assertThat(jdbc.queryForObject("select status from orders order by created_at limit 1", String.class))
                .isEqualTo("NEW");
    }

    @Test
    void theWidenedRoleCheckAcceptsTheTwoNewNamesAndStillRefusesAnythingElse() {
        migrateToTheVersionBeforeTheRolesStep();
        flyway("34").migrate();
        UUID owner = jdbc.queryForObject("select id from staff_users where email = 'owner@casa.test'", UUID.class);

        for (String roles : List.of("{ADMIN}", "{MANAGER}", "{CASHIER}", "{KITCHEN}", "{MANAGER,KITCHEN}")) {
            assertThat(jdbc.update("update staff_users set roles = ?::text[] where id = ?", roles, owner))
                    .as(roles).isEqualTo(1);
        }
        assertThatThrownBy(() -> jdbc.update("update staff_users set roles = '{WAITER}'::text[] where id = ?",
                owner)).as("a role the matrix does not know").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update staff_users set roles = '{}'::text[] where id = ?", owner))
                .as("a member with no role at all").isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theGrantAndTheTrailArriveEmptyEnforcingTheirOwnRulesFromTheFirstMoment() {
        migrateToTheVersionBeforeTheRolesStep();
        flyway("34").migrate();
        UUID owner = jdbc.queryForObject("select id from staff_users where email = 'owner@casa.test'", UUID.class);

        assertThat(jdbc.queryForObject("select count(*) from staff_override_grants", Integer.class))
                .as("no grant is invented for a restaurant that never asked for one").isZero();
        assertThat(jdbc.queryForObject("select count(*) from audit_events", Integer.class))
                .as("the trail starts at the first act after the step; nothing is backfilled").isZero();

        byte[] digest = new byte[32];
        Arrays.fill(digest, (byte) 9);
        UUID manager = UUID.randomUUID();
        jdbc.update("insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, "
                + "status) values (?, ?, 'manager@casa.test', 'Casa Manager', 'h', array['MANAGER']::text[], "
                + "'ACTIVE')", manager, restaurantId);
        assertThat(jdbc.update("""
                insert into staff_override_grants (id, restaurant_id, permission, token_hash, granted_by,
                    requested_by, expires_at)
                values (?, ?, 'ORDER_REFUND', ?, ?, ?, now() + interval '5 minutes')
                """, UUID.randomUUID(), restaurantId, digest, manager, owner)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("""
                insert into staff_override_grants (id, restaurant_id, permission, token_hash, granted_by,
                    requested_by, expires_at)
                values (?, ?, 'SETTINGS_TAX_WRITE', ?, ?, ?, now() + interval '5 minutes')
                """, UUID.randomUUID(), restaurantId, new byte[32], manager, owner))
                .as("a permission no grant can ever satisfy").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                insert into staff_override_grants (id, restaurant_id, permission, token_hash, granted_by,
                    requested_by, expires_at)
                values (?, ?, 'ORDER_REFUND', ?, ?, ?, now() + interval '5 minutes')
                """, UUID.randomUUID(), restaurantId, new byte[32], owner, owner))
                .as("a member cannot authorise their own act")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aRecordedActCannotBeRewrittenOrDeletedFromTheFirstMoment() {
        migrateToTheVersionBeforeTheRolesStep();
        flyway("34").migrate();
        UUID owner = jdbc.queryForObject("select id from staff_users where email = 'owner@casa.test'", UUID.class);
        jdbc.update("""
                insert into audit_events (id, restaurant_id, event, category, source, actor_user_id, actor_roles,
                    subject_type, subject_id, details)
                values (?, ?, 'ORDERING_PAUSED', 'SETTINGS', 'STAFF_CONSOLE', ?, array['ADMIN']::text[],
                    'RESTAURANT', ?, '{}'::jsonb)
                """, UUID.randomUUID(), restaurantId, owner, restaurantId);

        assertThatThrownBy(() -> jdbc.update("update audit_events set event = 'ORDERING_RESUMED'"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("delete from audit_events"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("select count(*) from audit_events", Integer.class)).isEqualTo(1);
    }

    private void migrateToTheVersionBeforeTheRolesStep() {
        migrateToTheVersionBeforeTheTabStep();
        assertThat(flyway("33").migrate().migrationsExecuted).isEqualTo(1);
    }

    // ------------------------------------------------- V34 to V35: cash at the counter and the staff order

    @Test
    void theCashStepLeavesEveryProviderPaymentAndEveryDinerOrderExactlyAsItWas() {
        migrateToTheVersionBeforeTheCashStep();
        Map<String, Integer> before = counts();

        assertThat(flyway("35").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForList("select channel from orders", String.class))
                .as("every order so far came from a QR code, which is what the default says").containsOnly(
                        "DINE_IN_QR");
        assertThat(jdbc.queryForObject("select count(*) from orders where created_by_staff_id is not null",
                Integer.class)).as("and none of them was entered by a member of staff").isZero();
        assertThat(jdbc.queryForList("select kind from dining_tables", String.class))
                .as("every table so far is a table").containsOnly("TABLE");
        // A payment written before this step was settled by a provider, not at a counter, which is the truth
        // the three null columns state.
        Map<String, Object> payment = jdbc.queryForMap("select provider, environment, tendered_centavos, "
                + "change_centavos, collected_by, client_request_id from payments limit 1");
        assertThat(payment.get("provider")).isEqualTo("FAKE");
        assertThat(payment.get("environment")).isEqualTo("TEST");
        assertThat(payment.get("tendered_centavos")).isNull();
        assertThat(payment.get("change_centavos")).isNull();
        assertThat(payment.get("collected_by")).isNull();
        assertThat(payment.get("client_request_id")).isNull();
    }

    @Test
    void theCashRulesAreEnforcedByTheDatabaseItselfFromTheFirstMoment() {
        migrateToTheVersionBeforeTheCashStep();
        flyway("35").migrate();
        UUID owner = jdbc.queryForObject("select id from staff_users where email = 'owner@casa.test'", UUID.class);

        // The change always follows from the tender: the database owns the equation, because the application is
        // one bug away from writing a drawer figure nothing can reconcile.
        assertThatThrownBy(() -> jdbc.update("update payments set provider = 'CASH', environment = 'NONE', "
                + "payment_method = 'cash', tendered_centavos = amount_centavos + 9000, "
                + "change_centavos = 8999, collected_by = ?, client_request_id = gen_random_uuid()", owner))
                .as("a tender 9,000 above the sale is 9,000 of change and nothing else")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update payments set provider = 'CASH', environment = 'NONE', "
                + "payment_method = 'cash', tendered_centavos = amount_centavos + 1000001, "
                + "change_centavos = 1000001, collected_by = ?, client_request_id = gen_random_uuid()", owner))
                .as("PHP 10,000 of change catches an extra zero; one centavo more is refused")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update payments set provider = 'CASH', environment = 'NONE', "
                + "payment_method = 'cash', tendered_centavos = amount_centavos + 9000, "
                + "change_centavos = 9000, collected_by = ?, client_request_id = gen_random_uuid()", owner))
                .as("a cash row keeps no hosted session, because there was never a provider")
                .isInstanceOf(DataIntegrityViolationException.class);
        // The one the cashier really took, on one named payment: by now the restaurant has a second order and a
        // share payment too, and only this row is the subject of the case.
        UUID paymentId = jdbc.queryForObject("select id from payments where order_id is not null "
                + "order by created_at limit 1", UUID.class);
        assertThat(jdbc.update("update payments set provider = 'CASH', environment = 'NONE', "
                + "payment_method = 'cash', provider_session_id = null, checkout_url = null, "
                + "provider_payment_id = null, lease_expires_at = null, "
                + "tendered_centavos = amount_centavos + 9000, change_centavos = 9000, collected_by = ?, "
                + "client_request_id = gen_random_uuid() where id = ?", owner, paymentId))
                .as("and the sale the cashier really took is representable").isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("update payments set provider = 'CASH', environment = 'TEST' "
                + "where order_id is not null"))
                .as("CASH and NONE are one fact stated twice")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update payments set tendered_centavos = 40000, "
                + "change_centavos = 9000, collected_by = ? where id = ?", owner, otherPayment()))
                .as("the three counter columns belong to a counter payment and to nothing else")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update payments set payment_method = 'bitcoin' where id = ?",
                otherPayment()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("update payments set payment_method = 'qrph' where id = ?", otherPayment()))
                .as("the five tender names the receipt prints").isEqualTo(1);
    }

    @Test
    void theSettleableIndexNarrowsSoASpentAttemptNoLongerBlocksTheCounter() {
        migrateToTheVersionBeforeTheCashStep();

        flyway("35").migrate();

        String definition = jdbc.queryForObject("select indexdef from pg_indexes "
                + "where indexname = 'payments_restaurant_order_key'", String.class);
        assertThat(definition).contains("CREATING").contains("PENDING").contains("PAID");
        assertThat(jdbc.queryForObject("select indexdef from pg_indexes "
                + "where indexname = 'payments_restaurant_share_key'", String.class))
                .contains("CREATING").contains("PENDING").contains("PAID");
        // The invariant every reader depends on is preserved exactly: at most one settleable payment per order.
        UUID orderId = jdbc.queryForObject("select id from orders order by created_at limit 1", UUID.class);
        jdbc.update("update payments set status = 'EXPIRED', paid_at = null, provider_session_id = null, "
                + "checkout_url = null where order_id = ?", orderId);
        assertThat(jdbc.update("""
                insert into payments (id, restaurant_id, order_id, provider, environment, status,
                    amount_centavos, provider_session_id, checkout_url)
                values (?, ?, ?, 'FAKE', 'TEST', 'PENDING', 31000, 'cs_second_attempt_0001',
                    'https://checkout.test/cs_second_attempt_0001')
                """, UUID.randomUUID(), restaurantId, orderId))
                .as("a second attempt after a spent one is now representable").isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("""
                insert into payments (id, restaurant_id, order_id, provider, environment, status,
                    amount_centavos, provider_session_id, checkout_url)
                values (?, ?, ?, 'FAKE', 'TEST', 'PENDING', 31000, 'cs_third_attempt_00001',
                    'https://checkout.test/cs_third_attempt_00001')
                """, UUID.randomUUID(), restaurantId, orderId))
                .as("but two live ones never are").isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theCounterServicePointIsOneTablePerRestaurantAndNoQrCodeResolvesToIt() {
        migrateToTheVersionBeforeTheCashStep();
        flyway("35").migrate();

        assertThat(jdbc.queryForObject("select count(*) from dining_tables where kind = 'COUNTER'",
                Integer.class)).as("nothing is created until the first takeout sale").isZero();
        UUID counter = UUID.randomUUID();
        assertThat(jdbc.update("insert into dining_tables (id, restaurant_id, label, kind, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) values (?, ?, 'Counter', "
                + "'COUNTER', sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", counter, restaurantId))
                .isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("insert into dining_tables (id, restaurant_id, label, kind, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, 'Counter 2', 'COUNTER', sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", UUID.randomUUID(), restaurantId))
                .as("one counter per restaurant").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update dining_tables set kind = 'KIOSK' where id = ?", counter))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private void migrateToTheVersionBeforeTheCashStep() {
        migrateToTheVersionBeforeTheRolesStep();
        assertThat(flyway("34").migrate().migrationsExecuted).isEqualTo(1);
    }

    // ------------------------------------------------ V35 to V36: the drawer, the two reads and the permit

    @Test
    void theShiftStepAddsItsTablesEmptyAndAttributesNoExistingMoneyToADrawer() {
        migrateToTheVersionBeforeTheShiftStep();
        Map<String, Integer> before = counts();

        assertThat(flyway("36").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        for (String table : List.of("shifts", "cash_movements", "z_reads", "restaurant_shift_counters")) {
            assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).as(table).isZero();
        }
        // Money taken before there was a drawer belongs to no drawer and to no closed day, which is the truth.
        Map<String, Object> payment = jdbc.queryForMap("select shift_id, z_read_id from payments limit 1");
        assertThat(payment.get("shift_id")).isNull();
        assertThat(payment.get("z_read_id")).isNull();
    }

    @Test
    void aRestaurantThatWasAlreadyTradingCarriesNoPermitAndTheDefaultSeries() {
        migrateToTheVersionBeforeTheShiftStep();

        flyway("36").migrate();

        Map<String, Object> restaurant = jdbc.queryForMap("select bir_permit_number, bir_permit_issued_on, "
                + "bir_permit_valid_until, bir_min, bir_serial_number, bir_accreditation_number, "
                + "invoice_series_prefix, invoice_series_start, invoice_series_end from restaurants");
        assertThat(restaurant.get("bir_permit_number")).as("QuickDish invents no registration data").isNull();
        assertThat(restaurant.get("bir_min")).isNull();
        assertThat(restaurant.get("bir_serial_number")).isNull();
        assertThat(restaurant.get("bir_accreditation_number")).isNull();
        assertThat(restaurant.get("invoice_series_prefix")).isNull();
        assertThat(restaurant.get("invoice_series_end")).isNull();
        assertThat(((Number) restaurant.get("invoice_series_start")).longValue())
                .as("a series that starts at one is the series every existing receipt was numbered in")
                .isEqualTo(1L);
    }

    @Test
    void onlyOneDrawerOfOneRestaurantIsOpenAtATime() {
        migrateToTheVersionBeforeTheShiftStep();
        flyway("36").migrate();
        UUID owner = jdbc.queryForObject("select id from staff_users where email = 'owner@casa.test'", UUID.class);

        assertThat(insertShift(owner, "OPEN")).isEqualTo(1);
        assertThatThrownBy(() -> insertShift(owner, "OPEN"))
                .as("a second open drawer is unrepresentable")
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("update shifts set status = 'CLOSED', closed_by = ?, closed_at = now(), "
                + "counted_centavos = 200000, expected_centavos = 200000, variance_centavos = 0, "
                + "close_request_id = gen_random_uuid() where status = 'OPEN'", owner);
        assertThat(insertShift(owner, "OPEN")).as("and the next one opens once the first is closed").isEqualTo(1);
    }

    /** A payment of this restaurant that is not the one the cash case converted, for the rules that need one. */
    private UUID otherPayment() {
        return jdbc.queryForObject("select id from payments where provider <> 'CASH' order by created_at limit 1",
                UUID.class);
    }

    private int insertShift(UUID actor, String status) {
        return jdbc.update("""
                insert into shifts (id, restaurant_id, business_date, status, opened_by, opened_at,
                    opening_float_centavos, open_request_id)
                values (?, ?, current_date, ?, ?, now(), 200000, gen_random_uuid())
                """, UUID.randomUUID(), restaurantId, status, actor);
    }

    private void migrateToTheVersionBeforeTheShiftStep() {
        migrateToTheVersionBeforeTheCashStep();
        assertThat(flyway("35").migrate().migrationsExecuted).isEqualTo(1);
    }

    // ------------------------------------------------------- V36 to V37: retention, consent and the register

    @Test
    void thePrivacyStepGivesEveryExistingRestaurantThePublishedDefaultPeriods() {
        migrateToTheVersionBeforeThePrivacyStep();
        Map<String, Integer> before = counts();

        assertThat(flyway("37").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        Map<String, Object> restaurant = jdbc.queryForMap("select claim_evidence_retention_days, "
                + "staff_change_retention_days, dsr_record_retention_days, consent_required_from, "
                + "privacy_notice_version from restaurants");
        assertThat(((Number) restaurant.get("claim_evidence_retention_days")).intValue()).isEqualTo(1825);
        assertThat(((Number) restaurant.get("staff_change_retention_days")).intValue()).isEqualTo(1095);
        assertThat(((Number) restaurant.get("dsr_record_retention_days")).intValue()).isEqualTo(1095);
        assertThat(restaurant.get("consent_required_from"))
                .as("a gate that is already closed would refuse every claim the morning after the deploy")
                .isNotNull();
        assertThat(restaurant.get("privacy_notice_version"))
                .as("nothing is published on a restaurant's behalf").isNull();
    }

    @Test
    void theRetentionPeriodsAreBoundedByTheDatabaseAsWellAsByTheSettingsScreen() {
        migrateToTheVersionBeforeThePrivacyStep();
        flyway("37").migrate();

        assertThatThrownBy(() -> jdbc.update("update restaurants set claim_evidence_retention_days = 1095"))
                .as("1095 days destroys evidence the examiner can still ask for")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update restaurants set claim_evidence_retention_days = 3651"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update restaurants set staff_change_retention_days = 364"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("update restaurants set claim_evidence_retention_days = 1216")).isEqualTo(1);
        assertThat(jdbc.update("update restaurants set claim_evidence_retention_days = 3650")).isEqualTo(1);
    }

    @Test
    void theProgramsOwnTablesArriveEmptyAndTheTrailAcceptsASystemRow() {
        migrateToTheVersionBeforeThePrivacyStep();
        flyway("37").migrate();

        for (String table : List.of("claim_consents", "data_subject_requests", "dsr_claim_links",
                "claim_evidence_corrections")) {
            assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).as(table).isZero();
        }
        // The widened check: a scheduled purge is nobody's act, so it carries no actor and no roles.
        assertThat(jdbc.update("""
                insert into audit_events (id, restaurant_id, event, category, source, actor_roles, subject_type,
                    subject_id, details)
                values (?, ?, 'CLAIM_EVIDENCE_PURGED', 'PRIVACY', 'SYSTEM', array[]::text[], 'STATUTORY_CLAIM',
                    ?, '{}'::jsonb)
                """, UUID.randomUUID(), restaurantId, UUID.randomUUID())).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("""
                insert into audit_events (id, restaurant_id, event, category, source, actor_user_id, actor_roles,
                    subject_type, subject_id, details)
                values (?, ?, 'ORDERING_PAUSED', 'SETTINGS', 'STAFF_CONSOLE', null, array[]::text[],
                    'RESTAURANT', ?, '{}'::jsonb)
                """, UUID.randomUUID(), restaurantId, restaurantId))
                .as("a member's act still always names the member and their roles")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aClaimsEvidenceBecomesDestroyableAndOnlyAllSixColumnsTogether() {
        migrateToTheVersionBeforeThePrivacyStep();
        UUID claimId = seedOneVerifiedClaim();

        flyway("37").migrate();

        assertThat(jdbc.queryForObject("select evidence_purged_at is null from statutory_claims where id = ?",
                Boolean.class, claimId)).as("nothing is purged by the step itself").isTrue();
        assertThatThrownBy(() -> jdbc.update("update statutory_claims set customer_name_ciphertext = null, "
                + "customer_name_nonce = null, customer_name_key_version = null where id = ?", claimId))
                .as("a decryptable number with no name beside it is the worst of both states")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("""
                update statutory_claims
                   set customer_name_key_version = null, customer_name_nonce = null,
                       customer_name_ciphertext = null, id_reference_key_version = null,
                       id_reference_nonce = null, id_reference_ciphertext = null,
                       evidence_purged_at = now(), evidence_purge_reason = 'RETENTION'
                 where id = ?
                """, claimId)).as("all six go together, and the purge says why").isEqualTo(1);
        Map<String, Object> claim = jdbc.queryForMap("select claim_type, status, id_reference_masked, "
                + "submitted_at from statutory_claims where id = ?", claimId);
        assertThat(claim.get("claim_type")).as("the register the examiner reads is untouched")
                .isEqualTo("SENIOR_CITIZEN");
        assertThat(claim.get("status")).isEqualTo("VERIFIED");
        assertThat(claim.get("id_reference_masked")).isEqualTo("****-1234");
    }

    private void migrateToTheVersionBeforeThePrivacyStep() {
        migrateToTheVersionBeforeTheShiftStep();
        assertThat(flyway("36").migrate().migrationsExecuted).isEqualTo(1);
    }

    /**
     * One verified Senior claim on the restaurant's existing order, as the counter would have left it. The
     * receipt-era seed already wrote one on that order, and one claim per order is the rule, so this reads the
     * claim that is there rather than inventing a second.
     */
    private UUID seedOneVerifiedClaim() {
        List<UUID> existing = jdbc.queryForList("select id from statutory_claims where status = 'VERIFIED'",
                UUID.class);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        UUID orderId = jdbc.queryForObject("select id from orders order by created_at limit 1", UUID.class);
        UUID actorId = jdbc.queryForObject("select id from staff_users where email = 'owner@casa.test'",
                UUID.class);
        UUID claimId = UUID.randomUUID();
        jdbc.update("""
                insert into statutory_claims
                  (id, restaurant_id, order_id, claim_type, status, id_type, id_reference_masked,
                   customer_name_key_version, customer_name_nonce, customer_name_ciphertext,
                   id_reference_key_version, id_reference_nonce, id_reference_ciphertext, submitted_at,
                   decided_at, decided_by)
                values (?, ?, ?, 'SENIOR_CITIZEN', 'VERIFIED', 'SENIOR_ID', '••••1234', 1,
                        decode('000000000000000000000000', 'hex'),
                        decode('0000000000000000000000000000000000', 'hex'), 1,
                        decode('000000000000000000000000', 'hex'),
                        decode('0000000000000000000000000000000000', 'hex'), now(), now(), ?)
                """, claimId, restaurantId, orderId, actorId);
        return claimId;
    }

    // ------------------------------------------------- V37 to V38: destinations, overrides and the tickets

    @Test
    void theRoutingStepAddsItsColumnsAndTableWithoutTouchingAnythingThatWasAlreadyThere() {
        migrateToTheVersionBeforeTheRoutingStep();
        insertStation(UUID.randomUUID(), restaurantId, "Bar", 0);
        Map<String, Integer> before = counts();
        List<Map<String, Object>> lines = kitchenLines();

        assertThat(flyway("38").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).isEqualTo(before);
        assertThat(kitchenLines()).as("no line the kitchen reads is rewritten").isEqualTo(lines);
        assertThat(jdbc.queryForObject("select version from flyway_schema_history order by installed_rank desc "
                + "limit 1", String.class)).isEqualTo("38");
        // A deploy changes nothing: every station still prints on the one kitchen board, no item overrides its
        // section, and every line that was already sold reads as the general kitchen ticket, which is where it went.
        assertThat(jdbc.queryForList("select destination from kitchen_stations", String.class))
                .containsOnly("KITCHEN_BOARD");
        Map<String, Object> product = jdbc.queryForMap("select station_override, station_id from products limit 1");
        assertThat(product.get("station_override")).isEqualTo(false);
        assertThat(product.get("station_id")).isNull();
        assertThat(jdbc.queryForList("select destination from order_items", String.class))
                .containsOnly("KITCHEN_BOARD");
    }

    @Test
    void everyInFlightOrderGetsOneKitchenTicketAndKeepsTodaysStationLabelsOnItsLines() {
        migrateToTheVersionBeforeTheRoutingStep();
        UUID stationId = UUID.randomUUID();
        insertStation(stationId, restaurantId, "Bar", 0);
        jdbc.update("update categories set station_id = ? where restaurant_id = ?", stationId, restaurantId);
        UUID tableId = jdbc.queryForObject("select id from dining_tables where restaurant_id = ?", UUID.class,
                restaurantId);
        KitchenFixtures.Seeded done = KitchenFixtures.order(jdbc, restaurantId, tableId, "Table 7", 21, "COMPLETED",
                31_000L, Instant.parse("2026-12-11T02:00:00Z"));
        KitchenFixtures.Seeded unpaid = KitchenFixtures.order(jdbc, restaurantId, tableId, "Table 7", 22,
                "AWAITING_PAYMENT", 31_000L, Instant.parse("2026-12-11T03:00:00Z"));
        UUID inFlight = jdbc.queryForObject("select id from orders where status = 'NEW' "
                + "order by created_at limit 1", UUID.class);

        flyway("38").migrate();

        // The order a cook has on the pass: one kitchen-board ticket mirroring where it had got to, so the board
        // looks identical across the deploy and the order completes with the tap-pair it would have taken anyway.
        Map<String, Object> ticket = jdbc.queryForMap("select station_id, station_name, status, started_at, "
                + "completed_at from order_destination_tickets where order_id = ?", inFlight);
        assertThat(ticket.get("station_id")).as("in-flight work is never retro-routed to a station's own board")
                .isNull();
        assertThat(ticket.get("station_name")).isNull();
        assertThat(ticket.get("status")).isEqualTo("NEW");
        assertThat(ticket.get("started_at")).isNull();
        assertThat(ticket.get("completed_at")).isNull();
        // Its lines keep the station the restaurant has them at today, so a station filter on a live board does
        // not silently empty mid-deploy.
        assertThat(jdbc.queryForList("select station_name from order_items where order_id = ?", String.class,
                inFlight)).containsOnly("Bar");
        assertThat(jdbc.queryForList("select distinct station_id from order_items where order_id = ?", UUID.class,
                inFlight)).containsExactly(stationId);
        assertThat(jdbc.queryForList("select destination from order_items where order_id = ?", String.class,
                inFlight)).as("the snapshot says where it really went").containsOnly("KITCHEN_BOARD");

        for (KitchenFixtures.Seeded other : List.of(done, unpaid)) {
            assertThat(jdbc.queryForObject("select count(*) from order_destination_tickets where order_id = ?",
                    Integer.class, other.orderId()))
                    .as("no path reads a ticket for an order that is finished or never paid").isZero();
            assertThat(jdbc.queryForList("select station_name from order_items where order_id = ?", String.class,
                    other.orderId())).containsOnlyNulls();
        }
    }

    @Test
    void anOrderAlreadyBeingPreparedGetsAStartedTicketStampedFromItsOwnTimeline() {
        migrateToTheVersionBeforeTheRoutingStep();
        UUID tableId = jdbc.queryForObject("select id from dining_tables where restaurant_id = ?", UUID.class,
                restaurantId);
        KitchenFixtures.Seeded cooking = KitchenFixtures.order(jdbc, restaurantId, tableId, "Table 7", 23,
                "PREPARING", 31_000L, Instant.parse("2026-12-11T05:00:00Z"));
        KitchenFixtures.Seeded ready = KitchenFixtures.order(jdbc, restaurantId, tableId, "Table 7", 24, "READY",
                31_000L, Instant.parse("2026-12-11T06:00:00Z"));

        flyway("38").migrate();

        for (KitchenFixtures.Seeded order : List.of(cooking, ready)) {
            Map<String, Object> ticket = jdbc.queryForMap("select status, started_at from "
                    + "order_destination_tickets where order_id = ?", order.orderId());
            assertThat(ticket.get("status")).as(order.orderNumber()).isEqualTo("PREPARING");
            assertThat(((java.sql.Timestamp) ticket.get("started_at")).toInstant())
                    .as("the time the order really started, read from the entry the customer can see")
                    .isEqualTo(jdbc.queryForObject("select occurred_at from order_status_events where order_id = ? "
                            + "and status = 'PREPARING'", java.sql.Timestamp.class, order.orderId()).toInstant());
        }
    }

    @Test
    void theNewRoutingRulesAreEnforcedByTheDatabaseItselfFromTheFirstMoment() {
        migrateToTheVersionBeforeTheRoutingStep();
        UUID stationId = UUID.randomUUID();
        insertStation(stationId, restaurantId, "Bar", 0);
        UUID other = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-azul', 'Casa Azul', true)",
                other);
        UUID foreignStation = UUID.randomUUID();
        insertStation(foreignStation, other, "Azul bar", 0);

        flyway("38").migrate();

        assertThatThrownBy(() -> jdbc.update("update kitchen_stations set destination = 'PRINTER' where id = ?",
                stationId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update products set station_id = ? where restaurant_id = ?",
                stationId, restaurantId))
                .as("a station without the override is a half-written answer")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update products set station_override = true, station_id = ? "
                + "where restaurant_id = ?", foreignStation, restaurantId))
                .as("another restaurant's station is unrepresentable")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("update products set station_override = true, station_id = ? where restaurant_id = ?",
                stationId, restaurantId))
                .as("the pair the two columns exist to express is accepted")
                .isEqualTo(counts().get("products"));

        UUID orderId = jdbc.queryForObject("select id from orders where status = 'NEW' "
                + "order by created_at limit 1", UUID.class);
        assertThatThrownBy(() -> jdbc.update("insert into order_destination_tickets (id, restaurant_id, order_id, "
                + "station_id, status) values (?, ?, ?, null, 'SERVED')", UUID.randomUUID(), restaurantId, orderId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("insert into order_destination_tickets (id, restaurant_id, order_id, "
                + "station_id, status) values (?, ?, ?, null, 'NEW')", UUID.randomUUID(), restaurantId, orderId))
                .as("one ticket per destination per order, with null counted as a value")
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update("insert into order_destination_tickets (id, restaurant_id, order_id, station_id, "
                + "station_name, status) values (?, ?, ?, ?, 'Bar', 'NEW')", UUID.randomUUID(), restaurantId,
                orderId, stationId)).as("and a station's own board is a second ticket of the same order")
                .isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("insert into order_destination_tickets (id, restaurant_id, order_id, "
                + "station_id, status) values (?, ?, ?, null, 'NEW')", UUID.randomUUID(), other, orderId))
                .as("a ticket can never name another restaurant's order")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aSoldLineIsStillRefusedEveryUpdateAfterTheBackfillRelabelledIt() {
        migrateToTheVersionBeforeTheRoutingStep();
        UUID stationId = UUID.randomUUID();
        insertStation(stationId, restaurantId, "Bar", 0);
        jdbc.update("update categories set station_id = ? where restaurant_id = ?", stationId, restaurantId);

        flyway("38").migrate();

        // The backfill switches the immutability trigger off for its one UPDATE; it must be on again afterwards,
        // or the values an item was sold at stop being protected.
        assertThatThrownBy(() -> jdbc.update("update order_items set quantity = 9"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update order_items set station_name = 'Grill'"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("delete from order_items"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForList("select station_name from order_items where station_name is not null",
                String.class)).as("what the backfill wrote is still there").isNotEmpty();
    }

    @Test
    void theRoutingStepIsRepeatableOnAnAlreadyMigratedDatabase() {
        migrateToTheVersionBeforeTheRoutingStep();
        insertStation(UUID.randomUUID(), restaurantId, "Bar", 0);
        Map<String, Integer> before = counts();
        flyway("38").migrate();
        int tickets = jdbc.queryForObject("select count(*) from order_destination_tickets", Integer.class);

        assertThat(flyway("38").migrate().migrationsExecuted).isZero();
        assertThat(flyway("38").info().current().getVersion().getVersion()).isEqualTo("38");
        assertThat(jdbc.queryForObject("select count(*) from order_destination_tickets", Integer.class))
                .as("the backfill ran once, for the orders that were in flight").isEqualTo(tickets);
        assertThat(counts()).isEqualTo(before);

        // And from nothing at all, which is what a fresh deployment does.
        flyway("38").clean();
        assertThat(flyway("38").migrate().targetSchemaVersion).isEqualTo("38");
        assertThat(jdbc.queryForObject("select count(*) from order_destination_tickets", Integer.class)).isZero();
    }

    private void migrateToTheVersionBeforeTheRoutingStep() {
        migrateToTheVersionBeforeThePrivacyStep();
        assertThat(flyway("37").migrate().migrationsExecuted).isEqualTo(1);
    }

    // ------------------------------------------------- the cashier program: registers, allocations, printing,
    // ------------------------------------------------- offline cash, the trail's new events and held carts

    /**
     * The step that gives every drawer a name. It is the one migration of this program that rewrites existing
     * rows, so it is the one a deployment can get wrong: an empty-schema run proves only that the columns parse.
     */
    @Test
    void theRegisterStepNamesEveryExistingShiftsDrawerWithoutLosingAShift() {
        migrateToTheVersionBeforeTheRegisterStep();
        UUID shiftId = seedOneOpenShiftAtV40();
        Map<String, Integer> before = counts();

        assertThat(flyway("41").migrate().migrationsExecuted).isEqualTo(1);

        assertThat(counts()).as("the restaurant's working day survived the step").isEqualTo(before);
        // Every restaurant gets one drawer, and every shift that already existed now points at it: a shift with
        // no register would be money attributed to nothing.
        assertThat(jdbc.queryForObject("select name from registers where restaurant_id = ?", String.class,
                restaurantId)).isEqualTo("Main register");
        assertThat(jdbc.queryForObject("select count(*) from shifts where register_id is null", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("select g.name from shifts s join registers g "
                        + "on g.restaurant_id = s.restaurant_id and g.id = s.register_id where s.id = ?",
                String.class, shiftId)).isEqualTo("Main register");
        assertThat(jdbc.queryForObject("select opening_float_centavos from shifts where id = ?", Long.class,
                shiftId)).as("the float the drawer was opened with is untouched").isEqualTo(200_000L);
    }

    @Test
    void theOneOpenDrawerRuleBecomesOnePerRegisterFromTheFirstMoment() {
        migrateToTheVersionBeforeTheRegisterStep();
        seedOneOpenShiftAtV40();
        flyway("41").migrate();
        UUID mainRegister = jdbc.queryForObject("select id from registers where restaurant_id = ?", UUID.class,
                restaurantId);
        UUID second = UUID.randomUUID();
        jdbc.update("insert into registers (id, restaurant_id, name, active, created_at) "
                + "values (?, ?, 'Kiosk register', true, now())", second, restaurantId);

        // A second drawer may trade at the same time, which is the whole point of the step.
        assertThat(openShiftOn(second)).isEqualTo(1);
        // The same drawer twice is still refused, which is the rule V36 wrote, now per register.
        assertThatThrownBy(() -> openShiftOn(mainRegister)).hasMessageContaining("shifts_one_open_key");
    }

    @Test
    void theAllocationStepLeavesEveryStoredPaymentAndReceiptExactlyAsItWas() {
        migrateToTheVersionBeforeTheRegisterStep();
        seedOneOpenShiftAtV40();
        Map<String, Object> paymentBefore = jdbc.queryForMap(
                "select status, amount_centavos, provider_payment_id, paid_at from payments order by created_at limit 1");
        Map<String, Integer> before = counts();

        assertThat(flyway("42").migrate().migrationsExecuted).isEqualTo(2);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForMap("select status, amount_centavos, provider_payment_id, paid_at from payments order by created_at limit 1"))
                .as("a payment taken before mixed tender reads back unchanged").isEqualTo(paymentBefore);
        // The ledger arrives empty: a bill that predates it has no row, which is what "this bill is its one
        // payment" is stored as.
        assertThat(jdbc.queryForObject("select count(*) from subject_settlements", Integer.class)).isZero();
    }

    @Test
    void aBillCanNeverBeStoredSettledForMoreThanItOwes() {
        migrateToTheVersionBeforeTheRegisterStep();
        seedOneOpenShiftAtV40();
        flyway("42").migrate();
        UUID orderId = jdbc.queryForObject("select id from orders order by created_at limit 1", UUID.class);

        assertThatThrownBy(() -> jdbc.update("insert into subject_settlements (id, restaurant_id, order_id, "
                        + "amount_due_centavos, settled_centavos, status, version, created_at, updated_at) "
                        + "values (?, ?, ?, 31000, 31001, 'OPEN', 0, now(), now())",
                UUID.randomUUID(), restaurantId, orderId))
                .hasMessageContaining("subject_settlements_settled_bounded");

        // And a bill that owes nothing is storable only as settled, so a zero bill is never left waiting.
        assertThatThrownBy(() -> jdbc.update("insert into subject_settlements (id, restaurant_id, order_id, "
                        + "amount_due_centavos, settled_centavos, status, version, created_at, updated_at) "
                        + "values (?, ?, ?, 31000, 31000, 'OPEN', 0, now(), now())",
                UUID.randomUUID(), restaurantId, orderId))
                .hasMessageContaining("subject_settlements_status_consistent");
    }

    @Test
    void theSettleableKeysStillAdmitOnlyOneLivePaymentPerBill() {
        migrateToTheVersionBeforeTheRegisterStep();
        seedOneOpenShiftAtV40();
        flyway("42").migrate();
        UUID orderId = jdbc.queryForObject("select id from orders order by created_at limit 1", UUID.class);

        // A failed attempt is not live, so it may sit alongside the settled one.
        assertThat(insertPayment(orderId, "FAILED")).isEqualTo(1);
        // One more checkout may be started for the bill, which is what lets a part-paid bill take its next
        // tender; two live at once is what the narrowed key refuses, so the second is the one that fails.
        assertThat(insertPayment(orderId, "CREATING")).isEqualTo(1);
        assertThatThrownBy(() -> insertPayment(orderId, "CREATING"))
                .hasMessageContaining("payments_restaurant_order_key");
    }

    @Test
    void thePrintingStepArrivesEmptyAndRefusesADocumentThatNamesTheWrongSubject() {
        migrateToTheVersionBeforeTheRegisterStep();
        seedOneOpenShiftAtV40();
        Map<String, Integer> before = counts();

        assertThat(flyway("43").migrate().migrationsExecuted).isEqualTo(3);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from print_jobs", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from register_printers", Integer.class)).isZero();
        UUID registerId = jdbc.queryForObject("select id from registers where restaurant_id = ?", UUID.class,
                restaurantId);
        // A roll width the product does not print on cannot be paired at all.
        assertThatThrownBy(() -> jdbc.update("insert into register_printers (id, restaurant_id, register_id, "
                        + "role, paper, transport, device_label, active, created_at, updated_at) "
                        + "values (?, ?, ?, 'RECEIPT', 'A4', 'WEBSERIAL', 'Epson', true, now(), now())",
                UUID.randomUUID(), restaurantId, registerId))
                .hasMessageContaining("register_printers_paper_valid");
    }

    @Test
    void theOfflineStepArrivesEmptyAndCanHoldNothingButCash() {
        migrateToTheVersionBeforeTheRegisterStep();
        seedOneOpenShiftAtV40();
        Map<String, Integer> before = counts();

        assertThat(flyway("44").migrate().migrationsExecuted).isEqualTo(4);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from offline_commands", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from catalog_snapshots", Integer.class)).isZero();
        UUID registerId = jdbc.queryForObject("select id from registers where restaurant_id = ?", UUID.class,
                restaurantId);
        jdbc.update("insert into catalog_snapshots (id, restaurant_id, version, digest, signature, issued_at) "
                        + "values (?, ?, 1, repeat('a', 64), repeat('b', 128), now())",
                UUID.randomUUID(), restaurantId);

        // A card payment is not merely hidden by a screen: it cannot be queued at all.
        assertThatThrownBy(() -> jdbc.update("insert into offline_commands (id, restaurant_id, register_id, "
                        + "snapshot_version, kind, state, payload, created_at) "
                        + "values (?, ?, ?, 1, 'COLLECT_CARD', 'QUEUED', '{}'::jsonb, now())",
                UUID.randomUUID(), restaurantId, registerId))
                .hasMessageContaining("offline_commands_kind_valid");
    }

    @Test
    void theTrailAcceptsTheProgramsNewEventsAndStillRefusesOneItDoesNotName() {
        migrateToTheVersionBeforeTheRegisterStep();
        seedOneOpenShiftAtV40();
        int eventsBefore = jdbc.queryForObject("select count(*) from audit_events", Integer.class);

        assertThat(flyway("45").migrate().migrationsExecuted).isEqualTo(5);

        assertThat(jdbc.queryForObject("select count(*) from audit_events", Integer.class)).isEqualTo(eventsBefore);
        // The trail the step widened: the program's own events are admitted and anything it does not name is
        // still refused. The constraint is read from the database rather than probed with an insert, because the
        // probe would have to compose a whole valid audit row and would then be testing that row's shape.
        String rule = jdbc.queryForObject("select pg_get_constraintdef(oid) from pg_constraint "
                + "where conname = 'audit_events_event_valid'", String.class);
        assertThat(rule).as("the widened rule is the one the step wrote").isNotBlank();
        // Every name V45 lists is admitted by the constraint the database now holds, and nothing else is: the two
        // are read against each other, so a name added to the file and not to the column cannot pass unnoticed.
        for (String event : eventsNamedBy("V45__cashier_program_audit_events.sql")) {
            assertThat(rule).as("%s is admitted", event).contains("'" + event + "'");
        }
        assertThat(rule).doesNotContain("SOMETHING_NEW");
    }

    @Test
    void theHeldCartStepArrivesEmptyAndKeepsACartHonestAboutItsTable() {
        migrateToTheVersionBeforeTheRegisterStep();
        seedOneOpenShiftAtV40();
        Map<String, Integer> before = counts();

        assertThat(flyway("46").migrate().migrationsExecuted).isEqualTo(6);

        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from held_carts", Integer.class)).isZero();
        // A dine-in cart names its table and a takeout cart names none, which is one biconditional rather than
        // two rules a screen has to remember.
        assertThatThrownBy(() -> jdbc.update("insert into held_carts (id, restaurant_id, held_by, channel, "
                        + "line_count, payload, state, held_at, created_at, updated_at) "
                        + "values (?, ?, ?, 'DINE_IN_STAFF', 1, '{}'::jsonb, 'HELD', now(), now(), now())",
                UUID.randomUUID(), restaurantId, staffId()))
                .hasMessageContaining("held_carts");
    }

    @Test
    void theWholeCashierProgramMigratesInSixStepsAndIsRepeatable() {
        migrateToTheVersionBeforeTheRegisterStep();
        seedOneOpenShiftAtV40();
        Map<String, Integer> before = counts();

        assertThat(flyway("46").migrate().migrationsExecuted)
                .as("a V40 database reaches the head in six steps").isEqualTo(6);
        assertThat(flyway("46").migrate().migrationsExecuted).isZero();
        assertThat(flyway("46").info().current().getVersion().getVersion()).isEqualTo("46");
        assertThat(counts()).as("the restaurant's working day survived all six").isEqualTo(before);

        // And from nothing at all, which is what a fresh deployment does.
        flyway("46").clean();
        assertThat(flyway("46").migrate().targetSchemaVersion).isEqualTo("46");
        for (String table : List.of("registers", "staff_terminal_credentials", "subject_settlements",
                "register_printers", "print_jobs", "catalog_snapshots", "offline_commands", "held_carts")) {
            assertThat(jdbc.queryForObject("select count(*) from " + table, Integer.class)).as(table).isZero();
        }
    }

    private void migrateToTheVersionBeforeTheRegisterStep() {
        migrateToTheVersionBeforeTheRoutingStep();
        // Every step from the routing one up to the drawer's own, so the seed below is a V40 database.
        assertThat(flyway("40").migrate().targetSchemaVersion).isEqualTo("40");
    }

    /** A drawer open on the one register this restaurant had before registers were named. */
    private UUID seedOneOpenShiftAtV40() {
        UUID shiftId = UUID.randomUUID();
        jdbc.update("insert into shifts (id, restaurant_id, business_date, status, opened_by, opened_at, "
                        + "opening_float_centavos, open_request_id) "
                        + "values (?, ?, date '2026-12-11', 'OPEN', ?, now(), 200000, ?)",
                shiftId, restaurantId, staffId(), UUID.randomUUID());
        return shiftId;
    }

    private UUID staffId() {
        return jdbc.queryForObject("select id from staff_users where restaurant_id = ? limit 1", UUID.class,
                restaurantId);
    }

    private int openShiftOn(UUID registerId) {
        return jdbc.update("insert into shifts (id, restaurant_id, register_id, business_date, status, "
                        + "opened_by, opened_at, opening_float_centavos, open_request_id) "
                        + "values (?, ?, ?, date '2026-12-12', 'OPEN', ?, now(), 100000, ?)",
                UUID.randomUUID(), restaurantId, registerId, staffId(), UUID.randomUUID());
    }

    private int insertPayment(UUID orderId, String status) {
        return jdbc.update("insert into payments (id, restaurant_id, order_id, provider, environment, status, "
                        + "amount_centavos, created_at, updated_at) "
                        + "values (?, ?, ?, 'FAKE', 'TEST', ?, 1000, now(), now())",
                UUID.randomUUID(), restaurantId, orderId, status);
    }

    /** Every quoted event name one migration lists, which is the set its CHECK is supposed to admit. */
    private static List<String> eventsNamedBy(String migration) {
        try (var stream = new org.springframework.core.io.ClassPathResource("db/migration/" + migration)
                .getInputStream()) {
            String sql = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            java.util.regex.Matcher names = java.util.regex.Pattern.compile("'([A-Z][A-Z0-9_]{3,})'")
                    .matcher(sql);
            List<String> events = new ArrayList<>();
            while (names.find()) {
                events.add(names.group(1));
            }
            assertThat(events).as("the step names the events it admits").isNotEmpty();
            return events;
        } catch (java.io.IOException problem) {
            throw new IllegalStateException(problem);
        }
    }

    private int insertAuditEvent(String event) {
        return jdbc.update("insert into audit_events (id, restaurant_id, event, actor_roles, source, "
                + "occurred_at) values (?, ?, ?, array['ADMIN']::text[], 'STAFF_CONSOLE', now())",
                UUID.randomUUID(), restaurantId, event);
    }

    // ------------------------------------------------------------------ the whole run, both ways round

    @Test
    void theFourStepsAreRepeatableOnAnAlreadyMigratedDatabaseAndRunFromNothingAtAll() {
        migrateToTheVersionBeforeTheRolesStep();
        seedOneVerifiedClaim();
        Map<String, Integer> before = counts();

        assertThat(flyway("37").migrate().migrationsExecuted)
                .as("a V33 database migrates to the head in four steps").isEqualTo(4);

        assertThat(flyway("37").migrate().migrationsExecuted).isZero();
        assertThat(flyway("37").info().current().getVersion().getVersion()).isEqualTo("37");
        assertThat(counts()).as("the restaurant's working day survived all four").isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from statutory_claims", Integer.class)).isEqualTo(1);

        // And from nothing at all, which is what a fresh deployment does.
        flyway("37").clean();
        assertThat(flyway("37").migrate().targetSchemaVersion).isEqualTo("37");
        assertThat(jdbc.queryForObject("select count(*) from shifts", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from audit_events", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from data_subject_requests", Integer.class)).isZero();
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
