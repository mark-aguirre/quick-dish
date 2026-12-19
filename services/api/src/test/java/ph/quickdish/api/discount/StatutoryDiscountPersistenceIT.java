package ph.quickdish.api.discount;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.crypto.CredentialCipherException;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.ordering.PricedOrder;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.ordering.StartCheckoutCommand;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class StatutoryDiscountPersistenceIT {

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
    @Autowired
    private ClaimEvidenceCipher evidenceCipher;
    @Autowired
    private BestEligibleDiscountSelector selector;

    private UUID restaurantId;
    private UUID otherRestaurantId;
    private UUID productId;
    private PendingCheckout order;
    private PricedOrder priced;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        restaurantId = restaurant("casa-verde", "Casa Verde");
        otherRestaurantId = restaurant("casa-azul", "Casa Azul");
        TableResolution table = table(restaurantId, "Casa Verde", "casa-verde", "Table 7");
        UUID categoryId = category(restaurantId);
        productId = product(restaurantId, categoryId, 112_000);
        order = checkout.start(new StartCheckoutCommand(table, UUID.randomUUID(),
                new CheckoutItems(List.of(new CheckoutItems.Line(productId, 1, null, List.of())))));
        priced = new PricedOrder(List.of(new PricedLine(productId, "Meal", 112_000,
                TaxTreatment.VATABLE, true, 1, "", List.of(), 112_000)), 112_000);
    }

    @Test
    void pendingClaimEncryptsEvidenceAndReturnsOnlyTheAuthorizedView() {
        StatutoryDiscountService.PendingClaim pending = discounts.createPending(
                new TenantId(restaurantId), order.orderId(), evidence());

        Map<String, Object> row = jdbc.queryForMap("select * from statutory_claims where id = ?", pending.claimId());
        assertThat(new String((byte[]) row.get("customer_name_ciphertext"), UTF_8))
                .doesNotContain("Juan Dela Cruz");
        assertThat(new String((byte[]) row.get("id_reference_ciphertext"), UTF_8))
                .doesNotContain("NCSC-12345678");
        assertThat(row.get("id_reference_masked")).isEqualTo("••••5678");
        assertThat(row.get("status")).isEqualTo("PENDING");

        StatutoryDiscountService.ClaimView view = discounts
                .findForOrder(new TenantId(restaurantId), order.orderId()).orElseThrow();
        assertThat(view.customerName()).isEqualTo("Juan Dela Cruz");
        assertThat(view.idReferenceMasked()).isEqualTo("••••5678");
        assertThat(view.idReferenceMasked()).doesNotContain("NCSC-12345678");
        assertThat(view.status()).isEqualTo(StatutoryClaimStatus.PENDING);
        assertThat(view.calculation().payableCentavos()).isEqualTo(80_000);
        assertThat(jdbc.queryForObject("select current_calculation_snapshot_id from orders where id = ?",
                UUID.class, order.orderId())).isEqualTo(pending.snapshotId());
    }

    @Test
    void evidenceCannotBeOpenedForAnotherRestaurantOrClaimContext() {
        UUID claimId = UUID.randomUUID();
        ClaimEvidenceCipher.SealedEvidence sealed = evidenceCipher.seal(
                new TenantId(restaurantId), claimId, "Juan Dela Cruz", "NCSC-12345678");

        assertThatThrownBy(() -> evidenceCipher.open(
                new TenantId(otherRestaurantId), claimId, sealed.name(), sealed.idReference()))
                .isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> evidenceCipher.open(
                new TenantId(restaurantId), UUID.randomUUID(), sealed.name(), sealed.idReference()))
                .isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void oneClaimPerOrderAndTenantScopedForeignKeysAreEnforced() {
        discounts.createPending(new TenantId(restaurantId), order.orderId(), evidence());

        assertThatThrownBy(() -> discounts.createPending(
                new TenantId(restaurantId), order.orderId(), evidence()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already has");
        assertThatThrownBy(() -> discounts.createPending(
                new TenantId(otherRestaurantId), order.orderId(), evidence()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("order");
    }

    /** V13, PWD-09: one statutory benefit per order, enforced by the database and not only by the service. */
    @Test
    void aSecondClaimOnTheSameOrderIsRefusedByTheDatabase() {
        discounts.createPending(new TenantId(restaurantId), order.orderId(), evidence());

        assertThatThrownBy(() -> jdbc.update("""
                insert into statutory_claims
                  (id, restaurant_id, order_id, claim_type, status, id_type, id_reference_masked,
                   customer_name_key_version, customer_name_nonce, customer_name_ciphertext,
                   id_reference_key_version, id_reference_nonce, id_reference_ciphertext, submitted_at)
                values (?, ?, ?, 'PWD', 'PENDING', 'PWD_ID', '••••1111', 1,
                        decode('000000000000000000000000', 'hex'),
                        decode('0000000000000000000000000000000000', 'hex'), 1,
                        decode('000000000000000000000000', 'hex'),
                        decode('0000000000000000000000000000000000', 'hex'), now())
                """, UUID.randomUUID(), restaurantId, order.orderId()))
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForObject("select count(*) from statutory_claims where order_id = ?",
                Integer.class, order.orderId())).isOne();
    }

    /** V7: a rejected claim is charged the amount the order was sold with, and records why. */
    @Test
    void aRejectedClaimIsChargedWhatTheOrderWasSoldWithAndRecordsTheReason() {
        StatutoryDiscountService.PendingClaim pending = discounts.createPending(
                new TenantId(restaurantId), order.orderId(), evidence());
        assertThat(pending.calculation().payableCentavos()).isEqualTo(80_000);

        StatutoryDiscountService.ClaimView view = discounts.reject(new TenantId(restaurantId),
                pending.claimId(), 0, UUID.randomUUID(), "ID could not be verified");

        assertThat(view.provisional()).isFalse();
        assertThat(view.calculation().vatExemptCentavos()).isZero();
        assertThat(view.calculation().discountCentavos()).isZero();
        assertThat(view.calculation().merchantDiscountCentavos()).isZero();
        assertThat(view.calculation().payableCentavos()).isEqualTo(112_000);
        assertThat(view.selection().selectedOption()).isEqualTo(DiscountSelectionOption.MERCHANT);
        assertThat(view.selection().reason()).isEqualTo(DiscountSelectionReason.CLAIM_REJECTED);
        assertThat(view.selection().provisional()).isFalse();
        assertThat(view.selection().statutoryBenefitForgoneCentavos()).isEqualTo(32_000);
        assertThat(jdbc.queryForObject("select total_centavos from orders where id = ?", Long.class,
                order.orderId())).isEqualTo(112_000L);
    }

    /** V11, design 9.7: the candidates are a function of immutable rows, so a verified claim cannot move. */
    @Test
    void theProvisionalAndFinalSelectionsAgreeWheneverTheClaimIsVerified() {
        StatutoryDiscountService.PendingClaim pending = discounts.createPending(
                new TenantId(restaurantId), order.orderId(), evidence());

        discounts.verify(new TenantId(restaurantId), pending.claimId(), 0, UUID.randomUUID());

        List<Map<String, Object>> selections = jdbc.queryForList("select provisional, selected_option, "
                + "selection_reason, merchant_payable_centavos, statutory_payable_centavos, "
                + "kept_merchant_discount_centavos from order_discount_selections where order_id = ? "
                + "order by provisional desc", order.orderId());
        assertThat(selections).hasSize(2);
        assertThat(selections.get(0).get("provisional")).isEqualTo(true);
        assertThat(selections.get(1).get("provisional")).isEqualTo(false);
        assertThat(selections).allSatisfy(selection -> {
            assertThat(selection.get("selected_option")).isEqualTo("STATUTORY");
            assertThat(selection.get("selection_reason")).isEqualTo("STATUTORY_LOWER_PAYABLE");
            assertThat(((Number) selection.get("merchant_payable_centavos")).longValue()).isEqualTo(112_000L);
            assertThat(((Number) selection.get("statutory_payable_centavos")).longValue()).isEqualTo(80_000L);
            assertThat(((Number) selection.get("kept_merchant_discount_centavos")).longValue()).isZero();
        });
    }

    /**
     * Release 2: the claimant's own preference decides the outcome, and it decides it the same way on both
     * writing paths. {@code decide} never takes it as a parameter - it reads the claim row it has locked - so
     * asserting the final selection is what proves the stored claim is the only authoritative source.
     */
    @Test
    void aStatutoryPreferenceIsStoredOnTheClaimAndHonouredOnBothPaths() {
        StatutoryDiscountService.PendingClaim pending = discounts.createPending(
                new TenantId(restaurantId), order.orderId(), evidence(DiscountPreference.STATUTORY));

        assertThat(jdbc.queryForObject("select customer_preference from statutory_claims where id = ?",
                String.class, pending.claimId())).isEqualTo("STATUTORY");
        assertThat(pending.selection().customerPreference()).isEqualTo(DiscountPreference.STATUTORY);
        assertThat(pending.selection().reason()).isEqualTo(DiscountSelectionReason.CUSTOMER_SELECTED_STATUTORY);
        assertThat(pending.calculation().payableCentavos()).isEqualTo(80_000);

        StatutoryDiscountService.ClaimView verified = discounts.verify(new TenantId(restaurantId),
                pending.claimId(), 0, UUID.randomUUID());

        assertThat(verified.selection().customerPreference()).isEqualTo(DiscountPreference.STATUTORY);
        assertThat(verified.selection().reason()).isEqualTo(DiscountSelectionReason.CUSTOMER_SELECTED_STATUTORY);
        assertThat(verified.calculation().payableCentavos()).isEqualTo(80_000);
        List<Map<String, Object>> rows = jdbc.queryForList("select provisional, customer_preference, "
                + "selection_reason from order_discount_selections where order_id = ? order by provisional desc",
                order.orderId());
        assertThat(rows).hasSize(2).allSatisfy(row -> {
            assertThat(row.get("customer_preference")).isEqualTo("STATUTORY");
            assertThat(row.get("selection_reason")).isEqualTo("CUSTOMER_SELECTED_STATUTORY");
        });
    }

    /**
     * The one lawful refusal of a claimant's request: keeping the merchant promotion while it costs them more
     * than the statutory benefit. It carries both payables and writes nothing, so the diner can resubmit.
     */
    @Test
    void aMerchantPreferenceThatCostsMoreIsRefusedByTypeAndWritesNothing() {
        int snapshotsBefore = count("select count(*) from calculation_snapshots where order_id = ?",
                order.orderId());

        UnlawfulDiscountPreferenceException refused = (UnlawfulDiscountPreferenceException)
                assertThatThrownBy(() -> discounts.createPending(new TenantId(restaurantId), order.orderId(),
                        evidence(DiscountPreference.MERCHANT)))
                        .isInstanceOf(UnlawfulDiscountPreferenceException.class)
                        .isNotInstanceOf(IllegalArgumentException.class)
                        .actual();

        assertThat(refused.merchantPayableCentavos()).isEqualTo(112_000);
        assertThat(refused.statutoryPayableCentavos()).isEqualTo(80_000);
        assertThat(count("select count(*) from statutory_claims where order_id = ?", order.orderId())).isZero();
        assertThat(count("select count(*) from order_discount_selections where order_id = ?",
                order.orderId())).isZero();
        assertThat(count("select count(*) from calculation_snapshots where order_id = ?", order.orderId()))
                .isEqualTo(snapshotsBefore);
    }

    /**
     * The other half of the status discrimination: a {@code CANCELLED} claim is a programming error for the
     * selector, not a refusal a client can act on. Neither writing path can hand it one - the decision refuses a
     * cancelled claim with a {@code 409} before the selector is reached and writes no row - and the selector's own
     * precondition throws {@link IllegalArgumentException}, which nothing catches, so it answers {@code 500}
     * rather than the {@code 422} the lawful refusal above answers.
     */
    @Test
    void aCancelledClaimIsADefectForTheSelectorAndNoFinalSelectionIsEverWrittenForOne() {
        StatutoryDiscountService.PendingClaim pending = discounts.createPending(
                new TenantId(restaurantId), order.orderId(), evidence());
        assertThat(discounts.cancelPendingClaim(new TenantId(restaurantId), order.orderId(), Instant.now()))
                .isTrue();

        ApiProblemException refused = (ApiProblemException) assertThatThrownBy(() -> discounts.verify(
                new TenantId(restaurantId), pending.claimId(), 0, UUID.randomUUID()))
                .isInstanceOf(ApiProblemException.class)
                .actual();

        assertThat(refused.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(count("select count(*) from order_discount_selections where order_id = ? and not provisional",
                order.orderId())).isZero();
        assertThat(count("""
                select count(*)
                  from order_discount_selections d
                  join statutory_claims c
                    on c.restaurant_id = d.restaurant_id and c.id = d.claim_id
                 where c.status = 'CANCELLED' and not d.provisional
                """)).isZero();
        assertThatThrownBy(() -> selector.select(new SelectionInput(StatutoryClaimType.SENIOR_CITIZEN,
                StatutoryClaimStatus.CANCELLED, DiscountPreference.BEST,
                List.of(new SelectionInput.SelectionLine(0, 112_000, 0, TaxTreatment.VATABLE, true, false, false)),
                List.of(), List.of())))
                .as("a defect, not the lawful refusal, so it is never translated to a 422")
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(UnlawfulDiscountPreferenceException.class)
                .hasMessage("a cancelled claim has no selection");
    }

    @Test
    void snapshotsAreAppendOnlyAndPreserveTheOriginalCalculation() {
        StatutoryDiscountService.PendingClaim pending = discounts.createPending(
                new TenantId(restaurantId), order.orderId(), evidence());
        jdbc.update("update products set price_centavos = 999999, tax_treatment = 'ZERO_RATED' where id = ?",
                productId);

        StatutoryDiscountService.ClaimView view = discounts
                .findForOrder(new TenantId(restaurantId), order.orderId()).orElseThrow();
        assertThat(view.calculation()).isEqualTo(pending.calculation());
        assertThat(view.calculation().grossCentavos()).isEqualTo(112_000);

        assertThatThrownBy(() -> jdbc.update(
                "update calculation_snapshots set payable_centavos = 1 where id = ?", pending.snapshotId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "delete from calculation_snapshots where id = ?", pending.snapshotId()))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void databaseRejectsBrokenSnapshotArithmeticAndIllegalClaimTransitions() {
        StatutoryDiscountService.PendingClaim pending = discounts.createPending(
                new TenantId(restaurantId), order.orderId(), evidence());

        assertThatThrownBy(() -> jdbc.update("""
                insert into calculation_snapshots
                  (id, restaurant_id, order_id, claim_id, calculation_version, policy_version,
                   claim_type, claim_status, provisional, gross_centavos, eligible_gross_centavos,
                   eligible_base_centavos, vat_exempt_centavos, discount_centavos,
                   non_eligible_centavos, payable_centavos, created_at)
                values (?, ?, ?, ?, 'QUICKDISH_CALCULATION_1.0', 'PH_STATUTORY_DISCOUNT_1.0',
                        'SENIOR_CITIZEN', 'PENDING', true, 100, 100, 90, 10, 20, 0, 99, now())
                """, UUID.randomUUID(), restaurantId, order.orderId(), pending.claimId()))
                .isInstanceOf(DataAccessException.class);

        jdbc.update("update statutory_claims set status = 'VERIFIED', version = version + 1, "
                + "decided_at = now(), decided_by = ? where id = ?", UUID.randomUUID(), pending.claimId());
        assertThatThrownBy(() -> jdbc.update(
                "update statutory_claims set status = 'REJECTED', version = version + 1, "
                        + "rejection_reason = 'changed' where id = ?",
                pending.claimId())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "update statutory_claims set decided_by = ? where id = ?",
                UUID.randomUUID(), pending.claimId())).isInstanceOf(DataAccessException.class);
    }

    @Test
    void regularSnapshotsAreVersionedAndPointTheOrderAtStoredAmounts() {
        int before = jdbc.queryForObject("select count(*) from calculation_snapshots where order_id = ?",
                Integer.class, order.orderId());
        CalculationSnapshot first = discounts.createRegularSnapshot(
                new TenantId(restaurantId), order.orderId(), priced);
        PricedOrder changed = new PricedOrder(List.of(new PricedLine(productId, "Meal", 50_000,
                TaxTreatment.VATABLE, false, 1, "", List.of(), 50_000)), 50_000);
        CalculationSnapshot second = discounts.createRegularSnapshot(
                new TenantId(restaurantId), order.orderId(), changed);

        assertThat(first.getId()).isNotEqualTo(second.getId());
        assertThat(first.calculation().grossCentavos()).isEqualTo(112_000);
        assertThat(second.calculation().payableCentavos()).isEqualTo(50_000);
        assertThat(jdbc.queryForObject("select count(*) from calculation_snapshots where order_id = ?",
                Integer.class, order.orderId())).isEqualTo(before + 2);
        assertThat(jdbc.queryForObject(
                "select current_calculation_snapshot_id from orders where id = ?", UUID.class, order.orderId()))
                .isEqualTo(second.getId());
    }

    @Test
    void frozenOrderCannotChangeItsSnapshotOrPayableAmount() {
        CalculationSnapshot snapshot = discounts.createRegularSnapshot(
                new TenantId(restaurantId), order.orderId(), priced);
        jdbc.update("update orders set frozen_calculation_snapshot_id = ?, calculation_frozen_at = now() "
                + "where id = ?", snapshot.getId(), order.orderId());

        assertThatThrownBy(() -> jdbc.update(
                "update orders set total_centavos = total_centavos + 1 where id = ?", order.orderId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> discounts.createRegularSnapshot(
                new TenantId(restaurantId), order.orderId(), priced))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("frozen");
    }

    private StatutoryDiscountService.ClaimEvidence evidence() {
        return evidence(DiscountPreference.BEST);
    }

    /** The diner's own acknowledgement of the privacy notice, which a claim cannot be created without. */
    private static StatutoryDiscountService.ClaimConsent consent() {
        return new StatutoryDiscountService.ClaimConsent("QUICKDISH_PRIVACY_NOTICE_1.0", true,
                ClaimConsentChannel.DINER_DEVICE, null);
    }

    /** The same claimant, stating what they want the selection to do. */
    private StatutoryDiscountService.ClaimEvidence evidence(DiscountPreference preference) {
        return new StatutoryDiscountService.ClaimEvidence(StatutoryClaimType.SENIOR_CITIZEN, preference,
                "Juan Dela Cruz", "NCSC", "NCSC-12345678", consent());
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private TableResolution table(UUID tenant, String restaurantName, String slug, String label) {
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, ?, sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, tenant, label);
        UUID chairId = UUID.randomUUID();
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, ordering_enabled, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext, "
                + "scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, "
                + "sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                chairId, tenant, tableId);
        return new TableResolution(new TenantId(tenant), tableId, label, chairId, "Chair 01", true,
                restaurantName, slug);
    }

    private UUID category(UUID tenant) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", id, tenant);
        return id;
    }

    private UUID product(UUID tenant, UUID categoryId, long price) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, display_position, "
                + "available) values (?, ?, ?, 'Meal', ?, 0, true)", id, tenant, categoryId, price);
        return id;
    }
}
