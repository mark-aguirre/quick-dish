package ph.quickdish.api.discount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.ordering.StartCheckoutCommand;

/**
 * What the database refuses to store about a discount selection, against a real PostgreSQL: a selection is a
 * permanent record, there is exactly one per snapshot, its reason agrees with the option it explains, and it can
 * never disagree with the snapshot or the claim it was written beside.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class DiscountSelectionPersistenceIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CheckoutService checkout;
    @Autowired
    private StatutoryDiscountService discounts;

    private UUID restaurantId;
    private UUID productId;
    private TableResolution table;
    private PendingCheckout order;
    private StatutoryDiscountService.PendingClaim claim;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        restaurantId = restaurant();
        table = table(restaurantId);
        productId = product(restaurantId, category(restaurantId), 112_000);
        order = order("selection-1");
        claim = discounts.createPending(new TenantId(restaurantId), order.orderId(), evidence());
    }

    @Test
    void aSelectionIsAPermanentRecord() {
        assertThatThrownBy(() -> jdbc.update("update order_discount_selections "
                + "set excluded_reward_line_count = 1 where snapshot_id = ?", claim.snapshotId()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("delete from order_discount_selections where snapshot_id = ?",
                claim.snapshotId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("select count(*) from order_discount_selections where snapshot_id = ?",
                Integer.class, claim.snapshotId())).isOne();
    }

    @Test
    void oneSnapshotCarriesExactlyOneSelection() {
        assertThatThrownBy(() -> insertSelection(order.orderId(), claim.snapshotId(), claim.claimId(),
                "STATUTORY", "STATUTORY_LOWER_PAYABLE", 112_000, 80_000, true))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aReasonThatDoesNotExplainItsOptionIsRefused() {
        UUID snapshotId = insertSnapshot(order.orderId(), claim.claimId(), true, 80_000);

        assertThatThrownBy(() -> insertSelection(order.orderId(), snapshotId, claim.claimId(),
                "MERCHANT", "STATUTORY_LOWER_PAYABLE", 112_000, 80_000, true))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertSelection(order.orderId(), snapshotId, claim.claimId(),
                "MERCHANT", "MERCHANT_LOWER_PAYABLE", 112_000, 80_000, true))
                .as("the recorded comparison must support the reason it states")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aSelectionWhoseSelectedCandidateIsNotWhatTheSnapshotStoredIsRefused() {
        UUID snapshotId = insertSnapshot(order.orderId(), claim.claimId(), true, 80_000);

        assertThatThrownBy(() -> insertSelection(order.orderId(), snapshotId, claim.claimId(),
                "STATUTORY", "STATUTORY_LOWER_PAYABLE", 112_000, 79_999, true))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aSelectionWhoseOrderDisagreesWithItsSnapshotOrItsClaimIsRefused() {
        PendingCheckout second = order("selection-2");
        StatutoryDiscountService.PendingClaim secondClaim = discounts.createPending(
                new TenantId(restaurantId), second.orderId(), evidence());
        UUID snapshotOfTheFirstOrder = insertSnapshot(order.orderId(), claim.claimId(), true, 80_000);
        UUID snapshotNamingAnotherOrdersClaim = insertSnapshot(second.orderId(), claim.claimId(), true, 80_000);

        assertThatThrownBy(() -> insertSelection(second.orderId(), snapshotOfTheFirstOrder,
                secondClaim.claimId(), "STATUTORY", "STATUTORY_LOWER_PAYABLE", 112_000, 80_000, true))
                .as("the snapshot belongs to another order").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertSelection(second.orderId(), snapshotNamingAnotherOrdersClaim,
                claim.claimId(), "STATUTORY", "STATUTORY_LOWER_PAYABLE", 112_000, 80_000, true))
                .as("the claim belongs to another order").isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aFinalSelectionCannotBeFiledAgainstAProvisionalSnapshot() {
        UUID provisionalSnapshot = insertSnapshot(order.orderId(), claim.claimId(), true, 80_000);
        UUID finalSnapshot = insertSnapshot(order.orderId(), claim.claimId(), false, 80_000);

        assertThatThrownBy(() -> insertSelection(order.orderId(), provisionalSnapshot, claim.claimId(),
                "STATUTORY", "STATUTORY_LOWER_PAYABLE", 112_000, 80_000, false))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertSelection(order.orderId(), finalSnapshot, claim.claimId(),
                "STATUTORY", "STATUTORY_LOWER_PAYABLE", 112_000, 80_000, true))
                .as("and a provisional selection cannot be filed against a final snapshot")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void cancellingAClaimWritesNoCalculationAndNoSelection() {
        int snapshots = count("select count(*) from calculation_snapshots where order_id = ?", order.orderId());

        assertThat(discounts.cancelPendingClaim(new TenantId(restaurantId), order.orderId(), Instant.now()))
                .isTrue();

        assertThat(jdbc.queryForObject("select status from statutory_claims where id = ?", String.class,
                claim.claimId())).isEqualTo("CANCELLED");
        assertThat(count("select count(*) from calculation_snapshots where order_id = ?", order.orderId()))
                .isEqualTo(snapshots);
        assertThat(count("select count(*) from order_discount_selections where order_id = ?", order.orderId()))
                .as("only the provisional selection checkout wrote").isOne();
        assertThat(count("""
                select count(*)
                  from order_discount_selections d
                  join statutory_claims c
                    on c.restaurant_id = d.restaurant_id and c.id = d.claim_id
                 where c.status = 'CANCELLED' and not d.provisional
                """)).isZero();
    }

    @Test
    void noFrozenSnapshotEverGrantsBothBenefitsOnTheSameOrder() {
        discounts.verify(new TenantId(restaurantId), claim.claimId(), 0, UUID.randomUUID());
        UUID current = jdbc.queryForObject("select current_calculation_snapshot_id from orders where id = ?",
                UUID.class, order.orderId());
        jdbc.update("update orders set frozen_calculation_snapshot_id = ?, calculation_frozen_at = now() "
                + "where id = ?", current, order.orderId());

        assertThat(count("""
                select count(*)
                  from calculation_snapshots s
                  join orders o
                    on o.restaurant_id = s.restaurant_id and o.frozen_calculation_snapshot_id = s.id
                 where s.vat_exempt_centavos + s.discount_centavos > 0
                   and s.merchant_discount_centavos <> (
                       select coalesce(sum(a.discount_centavos), 0)
                         from order_promotion_applications a
                         join promotion_reservations r
                           on r.restaurant_id = a.restaurant_id and r.order_id = a.order_id
                              and r.application_id = a.id
                        where a.restaurant_id = o.restaurant_id and a.order_id = o.id
                          and not (r.state = 'RELEASED' and r.release_reason = 'SUPERSEDED'))
                """)).isZero();
        assertThat(jdbc.queryForObject("select payable_centavos from calculation_snapshots where id = ?",
                Long.class, current)).isEqualTo(80_000L);
    }

    // ---------------------------------------------------------------------------------------- helpers

    /** A snapshot written straight to the table, so a selection can be filed against a chosen shape. */
    private UUID insertSnapshot(UUID orderId, UUID claimId, boolean provisional, long payable) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into calculation_snapshots
                  (id, restaurant_id, order_id, claim_id, calculation_version, policy_version, claim_type,
                   claim_status, provisional, gross_centavos, eligible_gross_centavos, eligible_base_centavos,
                   vat_exempt_centavos, discount_centavos, non_eligible_centavos, payable_centavos, created_at)
                values (?, ?, ?, ?, 'QUICKDISH_CALCULATION_3.0', 'PH_STATUTORY_DISCOUNT_1.0', 'SENIOR_CITIZEN',
                        ?, ?, 112000, 112000, 100000, 12000, 20000, 0, ?, now())
                """, id, restaurantId, orderId, claimId, provisional ? "PENDING" : "VERIFIED", provisional,
                payable);
        return id;
    }

    private void insertSelection(UUID orderId, UUID snapshotId, UUID claimId, String option, String reason,
            long merchantPayable, long statutoryPayable, boolean provisional) {
        jdbc.update("""
                insert into order_discount_selections
                  (id, restaurant_id, order_id, snapshot_id, claim_id, selection_version, selected_option,
                   selection_reason, customer_preference, merchant_payable_centavos, statutory_payable_centavos,
                   merchant_discount_forgone_centavos, statutory_benefit_forgone_centavos,
                   kept_merchant_discount_centavos, excluded_reward_line_count, provisional, created_at)
                values (?, ?, ?, ?, ?, 'QUICKDISH_DISCOUNT_SELECTION_1.0', ?, ?, null, ?, ?, 0, 0, 0, 0, ?, now())
                """, UUID.randomUUID(), restaurantId, orderId, snapshotId, claimId, option, reason,
                merchantPayable, statutoryPayable, provisional);
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private PendingCheckout order(String key) {
        return checkout.start(new StartCheckoutCommand(table, UUID.nameUUIDFromBytes(key.getBytes()),
                new CheckoutItems(List.of(new CheckoutItems.Line(productId, 1, null, List.of())))));
    }

    private StatutoryDiscountService.ClaimEvidence evidence() {
        return new StatutoryDiscountService.ClaimEvidence(StatutoryClaimType.SENIOR_CITIZEN,
                DiscountPreference.BEST, "Juan Dela Cruz", "NCSC", "NCSC-12345678", consent());
    }

    /** The diner's own acknowledgement of the privacy notice, which a claim cannot be created without. */
    private static StatutoryDiscountService.ClaimConsent consent() {
        return new StatutoryDiscountService.ClaimConsent("QUICKDISH_PRIVACY_NOTICE_1.0", true,
                ClaimConsentChannel.DINER_DEVICE, null);
    }

    private UUID restaurant() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) "
                + "values (?, 'casa-verde', 'Casa Verde', true)", id);
        return id;
    }

    private TableResolution table(UUID tenant) {
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, 'Table 7', sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, tenant);
        UUID chairId = UUID.randomUUID();
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, "
                + "ordering_enabled, scene_token_hash, scene_token_key_version, scene_token_nonce, "
                + "scene_token_ciphertext, scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, "
                + "sha256(gen_random_uuid()::text::bytea), 1, decode('000000000000000000000000', 'hex'), "
                + "'\\x01'::bytea, now())", chairId, tenant, tableId);
        return new TableResolution(new TenantId(tenant), tableId, "Table 7", chairId, "Chair 01", true,
                "Casa Verde", "casa-verde");
    }

    private UUID category(UUID tenant) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", id, tenant);
        return id;
    }

    private UUID product(UUID tenant, UUID categoryId, long price) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                + "display_position, available) values (?, ?, ?, 'Meal', ?, 0, true)",
                id, tenant, categoryId, price);
        return id;
    }
}
