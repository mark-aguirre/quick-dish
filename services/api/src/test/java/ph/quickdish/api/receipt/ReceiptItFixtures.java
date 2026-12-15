package ph.quickdish.api.receipt;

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
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.ClaimEvidenceCipher;
import ph.quickdish.api.tenant.VatRegistration;

/**
 * Seeds the rows a receipt is built from, the way checkout and the payment worker leave them: an order with its
 * lines, the frozen {@code CHARGE} snapshot it was charged under, its status timeline, and a {@code PAID} payment.
 *
 * <p>It writes the database directly rather than driving checkout, so a receipt test can state the sale it is about
 * in one line and vary one thing at a time — the tax identity, the registration, the claim, the refunds.
 */
final class ReceiptItFixtures {

    static final String CALCULATION_VERSION = "QUICKDISH_CALCULATION_3.0";
    static final String POLICY_VERSION = "PH_STATUTORY_DISCOUNT_1.0";

    private ReceiptItFixtures() {
    }

    /** One line to seed: the name, the units sold and the catalog gross of all of them. */
    record Line(String name, int quantity, long lineTotalCentavos, TaxTreatment taxTreatment, boolean eligible) {

        /** A VATable line no statutory claim may reach. */
        static Line plain(String name, int quantity, long lineTotalCentavos) {
            return new Line(name, quantity, lineTotalCentavos, TaxTreatment.VATABLE, false);
        }

        /** A VATable line a statutory claim may reach. */
        static Line eligible(String name, int quantity, long lineTotalCentavos) {
            return new Line(name, quantity, lineTotalCentavos, TaxTreatment.VATABLE, true);
        }
    }

    /**
     * What the order was charged, as the frozen snapshot records it. The defaults describe a plain sale: no
     * promotion, no claim, the whole catalog gross payable.
     */
    record Charged(VatRegistration registration, long merchantDiscountCentavos, long eligibleGrossCentavos,
            long eligibleBaseCentavos, long vatExemptCentavos, long statutoryDiscountCentavos,
            long payableCentavos) {

        static Charged plain(long gross) {
            return new Charged(VatRegistration.VAT_REGISTERED, 0, 0, 0, 0, 0, gross);
        }

        static Charged nonVat(long gross) {
            return new Charged(VatRegistration.NON_VAT, 0, 0, 0, 0, 0, gross);
        }
    }

    /** One seeded order: its identifiers, its diner token and the stored lines it sold. */
    record SeededOrder(UUID restaurantId, UUID orderId, UUID publicId, String orderNumber, UUID snapshotId,
            UUID paymentId, String token, List<UUID> itemIds) {

        TenantId tenant() {
            return new TenantId(restaurantId);
        }

        UUID line(int position) {
            return itemIds.get(position);
        }
    }

    static UUID restaurant(JdbcTemplate jdbc, String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug,
                "Casa Verde");
        return id;
    }

    /** The tax identity an administrator would have entered on the Tax and BIR card. */
    static void taxIdentity(JdbcTemplate jdbc, UUID restaurantId, VatRegistration registration,
            String registeredName, String tin, String birPermit) {
        jdbc.update("""
                update restaurants
                   set vat_registration = ?, tax_registered_name = ?, tin = ?, business_address = ?,
                       branch_code = ?, bir_permit = ?, invoice_series = ?
                 where id = ?
                """, registration.name(), registeredName, tin, "12 Mabini St., Makati", "0001", birPermit,
                birPermit == null ? null : "0001-5000", restaurantId);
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

    /** A paid order of a VAT-registered restaurant with no promotion and no claim. */
    static SeededOrder paidOrder(JdbcTemplate jdbc, UUID restaurantId, UUID tableId, int sequence, Instant at,
            List<Line> lines) {
        return order(jdbc, restaurantId, tableId, sequence, at, lines, "NEW", "PAID", "gcash",
                Charged.plain(gross(lines)));
    }

    /**
     * An order of this restaurant, with the payment its status implies.
     *
     * @param paymentStatus the payment row's status, or null for an order with no payment row at all
     */
    static SeededOrder order(JdbcTemplate jdbc, UUID restaurantId, UUID tableId, int sequence, Instant at,
            List<Line> lines, String orderStatus, String paymentStatus, String method, Charged charged) {
        return order(jdbc, null, restaurantId, tableId, sequence, at, lines, orderStatus, paymentStatus, method,
                charged, null);
    }

    /**
     * The same order with a verified statutory claim. The rows are written in the order the service writes them —
     * order, claim, snapshot — because a calculation snapshot is immutable once inserted, so the claim it names
     * has to exist first.
     *
     * @param claim the claim that priced the order, or null for an order with none
     */
    static SeededOrder order(JdbcTemplate jdbc, ClaimEvidenceCipher cipher, UUID restaurantId, UUID tableId,
            int sequence, Instant at, List<Line> lines, String orderStatus, String paymentStatus, String method,
            Charged charged, ClaimSeed claim) {
        UUID orderId = UUID.randomUUID();
        UUID publicId = UUID.randomUUID();
        LocalDate date = at.atZone(ZoneId.of("Asia/Manila")).toLocalDate();
        String number = "%tY%<tm%<td-%04d".formatted(date, sequence);
        String token = UUID.randomUUID().toString().replace("-", "") + "abcdefghijk";
        long gross = gross(lines);
        UUID chairId = jdbc.queryForObject(
                "select id from dining_chairs where table_id = ? order by display_order limit 1", UUID.class,
                tableId);
        List<String> path = switch (orderStatus) {
            case "AWAITING_PAYMENT" -> List.of("AWAITING_PAYMENT");
            case "COMPLETED" -> List.of("AWAITING_PAYMENT", "NEW", "PREPARING", "COMPLETED");
            case "CANCELLED" -> List.of("AWAITING_PAYMENT", "NEW", "CANCELLED");
            default -> List.of("AWAITING_PAYMENT", "NEW");
        };
        jdbc.update("insert into orders (id, restaurant_id, public_id, table_id, table_label, chair_id, chair_label, "
                + "restaurant_name, order_number, order_date, status, version, total_centavos, client_request_id, "
                + "request_fingerprint, access_token_hash, access_token_key_version, access_token_nonce, "
                + "access_token_ciphertext, created_at, updated_at) values (?, ?, ?, ?, 'Table 7', ?, 'Chair 01', "
                + "'Casa Verde', ?, ?, ?, ?, ?, ?, ?, ?, 1, decode('000000000000000000000000', 'hex'), ?, ?, ?)",
                orderId, restaurantId, publicId, tableId, chairId, number, date, orderStatus, path.size() - 1,
                charged.payableCentavos(), UUID.randomUUID(), new byte[32],
                sha256(token.getBytes(StandardCharsets.US_ASCII)), new byte[59], Timestamp.from(at),
                Timestamp.from(at));
        for (int index = 0; index < path.size(); index++) {
            jdbc.update("insert into order_status_events (id, restaurant_id, order_id, sequence, status, "
                    + "occurred_at) values (?, ?, ?, ?, ?, ?)", UUID.randomUUID(), restaurantId, orderId,
                    index + 1, path.get(index), Timestamp.from(at.plusSeconds(60L * index)));
        }

        UUID category = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", category, restaurantId, "Mains " + category);
        List<UUID> itemIds = new ArrayList<>(lines.size());
        for (int position = 0; position < lines.size(); position++) {
            Line line = lines.get(position);
            UUID product = UUID.randomUUID();
            long unit = line.lineTotalCentavos() / line.quantity();
            jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                    + "display_position, available, tax_treatment, statutory_discount_eligible) "
                    + "values (?, ?, ?, ?, ?, ?, true, ?, ?)", product, restaurantId, category,
                    line.name() + " " + product, unit, position, line.taxTreatment().name(), line.eligible());
            UUID itemId = UUID.randomUUID();
            jdbc.update("insert into order_items (id, restaurant_id, order_id, position, product_id, product_name, "
                    + "unit_price_centavos, quantity, note, line_total_centavos, tax_treatment, "
                    + "statutory_discount_eligible) values (?, ?, ?, ?, ?, ?, ?, ?, null, ?, ?, ?)",
                    itemId, restaurantId, orderId, position, product, line.name(), unit, line.quantity(),
                    line.lineTotalCentavos(), line.taxTreatment().name(), line.eligible());
            itemIds.add(itemId);
        }

        UUID claimId = claim == null ? null
                : verifiedClaim(jdbc, cipher, new TenantId(restaurantId), orderId, claim, at);
        UUID snapshotId = chargeSnapshot(jdbc, restaurantId, orderId, gross, charged, claimId,
                claim == null ? null : claim.claimType(), at);
        UUID paymentId = paymentStatus == null ? null
                : payment(jdbc, restaurantId, orderId, paymentStatus, charged.payableCentavos(), method, at);
        return new SeededOrder(restaurantId, orderId, publicId, number, snapshotId, paymentId, token,
                List.copyOf(itemIds));
    }

    /** The snapshot an order was charged under, with both of the order's pointers moved to it. */
    static UUID chargeSnapshot(JdbcTemplate jdbc, UUID restaurantId, UUID orderId, long gross, Charged charged,
            UUID claimId, String claimType, Instant at) {
        UUID id = UUID.randomUUID();
        long postPromotion = gross - charged.merchantDiscountCentavos();
        jdbc.update("insert into calculation_snapshots (id, restaurant_id, order_id, calculation_version, "
                + "policy_version, provisional, kind, gross_centavos, merchant_discount_centavos, "
                + "eligible_gross_centavos, eligible_base_centavos, vat_exempt_centavos, discount_centavos, "
                + "non_eligible_centavos, payable_centavos, vat_registration, claim_id, claim_type, "
                + "claim_status, created_at) "
                + "values (?, ?, ?, ?, ?, false, 'CHARGE', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, restaurantId, orderId, CALCULATION_VERSION, POLICY_VERSION, gross,
                charged.merchantDiscountCentavos(), charged.eligibleGrossCentavos(),
                charged.eligibleBaseCentavos(), charged.vatExemptCentavos(),
                charged.statutoryDiscountCentavos(), postPromotion - charged.eligibleGrossCentavos(),
                charged.payableCentavos(), charged.registration().name(), claimId, claimType,
                claimId == null ? null : "VERIFIED", Timestamp.from(at));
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
                paid ? Timestamp.from(at.plusSeconds(30)) : null, Timestamp.from(at), Timestamp.from(at));
        return id;
    }

    /** Moves a paid payment's {@code paid_at}, which is how the sweep's order is set up. */
    static void paidAt(JdbcTemplate jdbc, UUID paymentId, Instant at) {
        jdbc.update("update payments set paid_at = ? where id = ?", Timestamp.from(at), paymentId);
    }

    /** The claim an order carries: the type, the evidence and the staff member who verified it. */
    record ClaimSeed(String claimType, String customerName, String idReference, UUID decidedBy) {
    }

    /** A verified Senior or PWD claim of this order, with real evidence sealed by the production cipher. */
    private static UUID verifiedClaim(JdbcTemplate jdbc, ClaimEvidenceCipher cipher, TenantId tenant,
            UUID orderId, ClaimSeed claim, Instant at) {
        UUID claimId = UUID.randomUUID();
        ClaimEvidenceCipher.SealedEvidence sealed = cipher.seal(tenant, claimId, claim.customerName(),
                claim.idReference());
        jdbc.update("""
                insert into statutory_claims (id, restaurant_id, order_id, claim_type, status, version,
                    customer_preference, id_type, id_reference_masked, customer_name_key_version,
                    customer_name_nonce, customer_name_ciphertext, id_reference_key_version,
                    id_reference_nonce, id_reference_ciphertext, submitted_at, decided_at, decided_by)
                values (?, ?, ?, ?, 'VERIFIED', 0, 'BEST', 'SENIOR_CITIZEN_ID', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, claimId, tenant.value(), orderId, claim.claimType(),
                ClaimEvidenceCipher.mask(claim.idReference()), sealed.name().keyVersion(),
                sealed.name().nonce(), sealed.name().ciphertext(), sealed.idReference().keyVersion(),
                sealed.idReference().nonce(), sealed.idReference().ciphertext(), Timestamp.from(at),
                Timestamp.from(at), claim.decidedBy());
        return claimId;
    }

    /**
     * One refund of this order, as the refund service leaves it. The resulting snapshot is a remainder row of the
     * same order, which the refund table requires.
     *
     * @param kind {@code FULL}, {@code AMOUNT} or {@code LINES}
     */
    static UUID refund(JdbcTemplate jdbc, TransactionTemplate transactions, SeededOrder order, UUID actorId,
            String kind, String status, long amount, long gross, long merchantDiscount, long vatExempt,
            long statutoryDiscount, Instant at) {
        // The refund row and its payment counters are proved against each other when the transaction commits, so
        // they are written in one, exactly as the refund service writes them.
        return transactions.execute(ignored -> refundRow(jdbc, order, actorId, kind, status, amount, gross,
                merchantDiscount, vatExempt, statutoryDiscount, at));
    }

    private static UUID refundRow(JdbcTemplate jdbc, SeededOrder order, UUID actorId, String kind, String status,
            long amount, long gross, long merchantDiscount, long vatExempt, long statutoryDiscount, Instant at) {
        UUID refundId = UUID.randomUUID();
        UUID remainder = UUID.randomUUID();
        jdbc.update("insert into calculation_snapshots (id, restaurant_id, order_id, calculation_version, "
                + "policy_version, provisional, kind, gross_centavos, merchant_discount_centavos, "
                + "eligible_gross_centavos, eligible_base_centavos, vat_exempt_centavos, discount_centavos, "
                + "non_eligible_centavos, payable_centavos, created_at) "
                + "values (?, ?, ?, ?, ?, false, 'REFUND_REMAINDER', 0, 0, 0, 0, 0, 0, 0, 0, ?)",
                remainder, order.restaurantId(), order.orderId(), CALCULATION_VERSION, POLICY_VERSION,
                Timestamp.from(at));
        boolean settled = "SUCCEEDED".equals(status) || "FAILED".equals(status);
        jdbc.update("""
                insert into order_refunds (id, restaurant_id, order_id, payment_id, resulting_snapshot_id, kind,
                    status, amount_centavos, gross_centavos, merchant_discount_centavos, vat_exempt_centavos,
                    statutory_discount_centavos, reason_code, actor_id, client_request_id, provider, environment,
                    provider_refund_id, provider_reason, failure_code, requested_at, settled_at, created_at,
                    updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'WRONG_ORDER', ?, ?, 'FAKE', 'TEST', ?,
                    'requested_by_customer', ?, ?, ?, ?, ?)
                """, refundId, order.restaurantId(), order.orderId(), order.paymentId(), remainder, kind, status,
                amount, gross, merchantDiscount, vatExempt, statutoryDiscount, actorId, UUID.randomUUID(),
                "rf_" + UUID.randomUUID().toString().replace("-", ""),
                "FAILED".equals(status) ? "PROVIDER_REFUSED" : null, Timestamp.from(at),
                settled ? Timestamp.from(at) : null, Timestamp.from(at), Timestamp.from(at));
        if ("SUCCEEDED".equals(status)) {
            jdbc.update("update payments set refunded_centavos = refunded_centavos + ? where id = ?", amount,
                    order.paymentId());
        } else if (!"FAILED".equals(status)) {
            jdbc.update("update payments set refund_pending_centavos = refund_pending_centavos + ? where id = ?",
                    amount, order.paymentId());
        }
        return refundId;
    }

    /** One refunded line of a by-line refund. */
    static void refundLine(JdbcTemplate jdbc, SeededOrder order, UUID refundId, UUID orderItemId, int quantity,
            long gross, long amount) {
        jdbc.update("insert into order_refund_lines (id, restaurant_id, order_id, refund_id, order_item_id, "
                + "quantity, gross_centavos, amount_centavos) values (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), order.restaurantId(), order.orderId(), refundId, orderItemId, quantity, gross,
                amount);
    }

    /** The staff member a seeded token belongs to, which a refund and a print both name. */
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
