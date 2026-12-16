package ph.quickdish.api.receipt;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.ordering.PublicOrderView;
import ph.quickdish.api.tenant.VatRegistration;

/**
 * The frozen rows one receipt is built from: the order as it was placed, the calculation it was charged under, the
 * lines as they were sold and the claim that priced them. Every statement is scoped by restaurant id and reads
 * append-only rows only, so two reads of the same receipt can never disagree.
 *
 * <p>The merchant discount each line carries is read twice over, because a receipt needs both numbers. What the
 * line was <em>sold</em> with is what the diner's own order page shows. What the frozen calculation
 * <em>kept</em> is what the amount block is derived from, and the two differ on an order whose claim superseded a
 * comparable campaign: that campaign's discount was recognised at checkout and then bettered by the statutory
 * benefit, so it sits on the line and not in the charged total.
 */
@Service
class ReceiptQuery {

    /** The {@code order_items.source} value of a line a merchant campaign added. */
    private static final String REWARD_SOURCE = "PROMOTION_REWARD";

    private final JdbcClient jdbc;

    ReceiptQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Whether the order belongs to this restaurant at all. An order of another tenant and an unknown one are the
     * same answer, so a foreign id discloses nothing.
     */
    @Transactional(readOnly = true)
    public boolean orderExists(TenantId tenant, UUID orderId) {
        return jdbc.sql("select exists(select 1 from orders where restaurant_id = :tenant and id = :orderId)")
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query(Boolean.class)
                .single();
    }

    /**
     * The order and the calculation it was charged under, or empty when it carries no frozen charge snapshot,
     * which is the one historical case a receipt cannot be issued for.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ChargedOrder> chargedOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return jdbc.sql("""
                select o.order_number, o.created_at, o.table_label, o.chair_label, o.status,
                       (select max(e.occurred_at) from order_status_events e
                         where e.restaurant_id = o.restaurant_id and e.order_id = o.id
                           and e.status = 'CANCELLED') as cancelled_at,
                       cs.id as snapshot_id, cs.vat_registration, cs.gross_centavos,
                       cs.merchant_discount_centavos, cs.eligible_gross_centavos, cs.eligible_base_centavos,
                       cs.vat_exempt_centavos, cs.discount_centavos, cs.payable_centavos,
                       o.service_charge_centavos
                  from orders o
                  join calculation_snapshots cs
                    on cs.restaurant_id = o.restaurant_id and cs.id = o.frozen_calculation_snapshot_id
                 where o.restaurant_id = :tenant and o.id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> new ChargedOrder(rs.getString("order_number"),
                        instant(rs.getObject("created_at", OffsetDateTime.class)), rs.getString("table_label"),
                        rs.getString("chair_label"), OrderStatus.valueOf(rs.getString("status")),
                        instant(rs.getObject("cancelled_at", OffsetDateTime.class)),
                        rs.getObject("snapshot_id", UUID.class),
                        new ReceiptAmounts.Snapshot(
                                VatRegistration.orDefault(rs.getString("vat_registration")),
                                rs.getLong("gross_centavos"), rs.getLong("merchant_discount_centavos"),
                                rs.getLong("eligible_gross_centavos"), rs.getLong("eligible_base_centavos"),
                                rs.getLong("vat_exempt_centavos"), rs.getLong("discount_centavos"),
                                rs.getLong("payable_centavos"), rs.getLong("service_charge_centavos"))))
                .optional();
    }

    /** Whether this restaurant has that share at all. A share of another tenant answers exactly as an unknown one. */
    @Transactional(readOnly = true)
    public boolean shareExists(TenantId tenant, UUID shareId) {
        return jdbc.sql("select exists(select 1 from tab_shares where restaurant_id = :tenant and id = :shareId)")
                .param("tenant", tenant.value())
                .param("shareId", shareId)
                .query(Boolean.class)
                .single();
    }

    /**
     * One share of a tab and the calculation it was charged under. A share is a complete sale in its own right —
     * it has an amount, an allocation of lines, at most one claim and one payment — so the amount block of its
     * receipt is computed by exactly the same function an order's is.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ChargedShare> chargedShare(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        return jdbc.sql("""
                select t.tab_number, t.table_label, t.created_at as opened_at, s.label, s.chair_label,
                       s.service_charge_centavos,
                       (select count(*) from orders o
                         where o.restaurant_id = t.restaurant_id and o.tab_id = t.id)       as round_count,
                       cs.id as snapshot_id, cs.vat_registration, cs.gross_centavos,
                       cs.merchant_discount_centavos, cs.eligible_gross_centavos, cs.eligible_base_centavos,
                       cs.vat_exempt_centavos, cs.discount_centavos, cs.payable_centavos
                  from tab_shares s
                  join tabs t on t.restaurant_id = s.restaurant_id and t.id = s.tab_id
                  join calculation_snapshots cs
                    on cs.restaurant_id = s.restaurant_id and cs.id = s.calculation_snapshot_id
                 where s.restaurant_id = :tenant and s.id = :shareId
                """)
                .param("tenant", tenant.value())
                .param("shareId", shareId)
                .query((rs, row) -> new ChargedShare(rs.getInt("tab_number"), rs.getString("table_label"),
                        rs.getString("label"), rs.getString("chair_label"), rs.getLong("round_count"),
                        rs.getObject("opened_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("snapshot_id", UUID.class),
                        new ReceiptAmounts.Snapshot(
                                VatRegistration.orDefault(rs.getString("vat_registration")),
                                rs.getLong("gross_centavos"), rs.getLong("merchant_discount_centavos"),
                                rs.getLong("eligible_gross_centavos"), rs.getLong("eligible_base_centavos"),
                                rs.getLong("vat_exempt_centavos"), rs.getLong("discount_centavos"),
                                rs.getLong("payable_centavos"), rs.getLong("service_charge_centavos"))))
                .optional();
    }

    /**
     * The parts of the rounds' lines this share paid for. On an even split they are the diner's own 1/N portions,
     * which is why the printed quantity is the whole line's and the amount is this share's part of it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<SoldLine> shareLines(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        return jdbc.sql("""
                select si.order_item_id, i.product_name, coalesce(si.quantity, i.quantity) as quantity,
                       i.unit_price_centavos, si.gross_centavos, si.merchant_discount_centavos,
                       si.tax_treatment, si.statutory_discount_eligible, i.source, i.bundle_instance_id,
                       i.reward_promotion_name, i.bundle_promotion_name
                  from tab_share_items si
                  join order_items i
                    on i.restaurant_id = si.restaurant_id and i.order_id = si.order_id and i.id = si.order_item_id
                  join orders o on o.restaurant_id = si.restaurant_id and o.id = si.order_id
                 where si.restaurant_id = :tenant and si.share_id = :shareId
                 order by o.tab_round_sequence, i.position
                """)
                .param("tenant", tenant.value())
                .param("shareId", shareId)
                .query((rs, row) -> {
                    long gross = rs.getLong("gross_centavos");
                    long discount = rs.getLong("merchant_discount_centavos");
                    return new SoldLine(rs.getObject("order_item_id", UUID.class), rs.getString("product_name"),
                            rs.getInt("quantity"), rs.getLong("unit_price_centavos"), gross, discount, discount,
                            0, TaxTreatment.valueOf(rs.getString("tax_treatment")),
                            rs.getBoolean("statutory_discount_eligible"),
                            REWARD_SOURCE.equals(rs.getString("source")),
                            rs.getObject("bundle_instance_id", UUID.class) != null,
                            rs.getString("reward_promotion_name"), rs.getString("bundle_promotion_name"));
                })
                .list();
    }

    /** The claim made on one share, with its state as it stands now and never the holder's name. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Claim> shareClaim(TenantId tenant, UUID shareId) {
        return jdbc.sql("""
                select sc.claim_type, sc.status, sc.id_reference_masked, sc.id_type
                  from statutory_claims sc
                 where sc.restaurant_id = :tenant and sc.tab_share_id = :shareId
                """)
                .param("tenant", tenant.value())
                .param("shareId", shareId)
                .query((rs, row) -> new Claim(StatutoryClaimType.valueOf(rs.getString("claim_type")),
                        StatutoryClaimStatus.valueOf(rs.getString("status")),
                        rs.getString("id_reference_masked"), rs.getString("id_type")))
                .optional();
    }

    /**
     * The lines as they were sold, each with the merchant discount the charged calculation kept on it and the
     * discount a non-comparable campaign put on it. A line a campaign added, a bundle line and a line such a
     * campaign discounted are all out of a statutory claim's reach, which is what decides the tax class the line
     * is reported under.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<SoldLine> soldLines(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return jdbc.sql("""
                select i.id, i.product_name, i.quantity, i.unit_price_centavos, i.line_total_centavos,
                       i.merchant_discount_centavos, i.tax_treatment, i.statutory_discount_eligible, i.source,
                       i.bundle_instance_id, i.reward_promotion_name, i.bundle_promotion_name,
                       coalesce(sum(d.discount_centavos) filter (
                           where not (coalesce(res.state, '') = 'RELEASED'
                                      and coalesce(res.release_reason, '') = 'SUPERSEDED')), 0)
                           as kept_discount_centavos,
                       coalesce(sum(d.discount_centavos) filter (
                           where a.promotion_type not in ('PERCENTAGE', 'FIXED_AMOUNT')), 0)
                           as retained_discount_centavos
                  from order_items i
                  left join order_promotion_adjustments d
                    on d.restaurant_id = i.restaurant_id and d.order_id = i.order_id and d.order_item_id = i.id
                  left join order_promotion_applications a
                    on a.restaurant_id = d.restaurant_id and a.order_id = d.order_id and a.id = d.application_id
                  left join promotion_reservations res
                    on res.restaurant_id = a.restaurant_id and res.order_id = a.order_id
                       and res.application_id = a.id
                 where i.restaurant_id = :tenant and i.order_id = :orderId
                 group by i.id, i.position, i.product_name, i.quantity, i.unit_price_centavos,
                          i.line_total_centavos, i.merchant_discount_centavos, i.tax_treatment,
                          i.statutory_discount_eligible, i.source, i.bundle_instance_id, i.reward_promotion_name,
                          i.bundle_promotion_name
                 order by i.position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> new SoldLine(rs.getObject("id", UUID.class), rs.getString("product_name"),
                        rs.getInt("quantity"), rs.getLong("unit_price_centavos"),
                        rs.getLong("line_total_centavos"), rs.getLong("merchant_discount_centavos"),
                        rs.getLong("kept_discount_centavos"), rs.getLong("retained_discount_centavos"),
                        TaxTreatment.valueOf(rs.getString("tax_treatment")),
                        rs.getBoolean("statutory_discount_eligible"),
                        REWARD_SOURCE.equals(rs.getString("source")),
                        rs.getObject("bundle_instance_id", UUID.class) != null,
                        rs.getString("reward_promotion_name"), rs.getString("bundle_promotion_name")))
                .list();
    }

    /** The selected modifiers of each line, by stored line, in the order the diner chose them. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, List<PublicOrderView.Modifier>> modifiers(TenantId tenant, UUID orderId) {
        Map<UUID, List<PublicOrderView.Modifier>> chosen = new HashMap<>();
        jdbc.sql("""
                select order_item_id, group_name, option_name, price_delta_centavos
                  from order_item_modifiers
                 where restaurant_id = :tenant and order_id = :orderId
                 order by position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> Map.entry(rs.getObject("order_item_id", UUID.class),
                        new PublicOrderView.Modifier(rs.getString("group_name"), rs.getString("option_name"),
                                rs.getLong("price_delta_centavos"))))
                .list()
                .forEach(entry -> chosen.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                        .add(entry.getValue()));
        return Map.copyOf(chosen);
    }

    /**
     * The claim of one order with its state as it stands now, so a claim decided after the receipt was issued
     * reads as decided while the amounts never move. The holder's name is not here: it is staff-only and is read
     * through the discount feature's own service, which owns the cipher.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Claim> claim(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select sc.claim_type, sc.status, sc.id_reference_masked, sc.id_type
                  from statutory_claims sc
                 where sc.restaurant_id = :tenant and sc.order_id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((rs, row) -> new Claim(StatutoryClaimType.valueOf(rs.getString("claim_type")),
                        StatutoryClaimStatus.valueOf(rs.getString("status")),
                        rs.getString("id_reference_masked"), rs.getString("id_type")))
                .optional();
    }

    /**
     * The display name of the staff member who printed, read at print time. A member who no longer exists reads as
     * no name rather than failing a print that was already made.
     */
    @Transactional(readOnly = true)
    public String staffDisplayName(TenantId tenant, UUID staffId) {
        return jdbc.sql("select display_name from staff_users where restaurant_id = :tenant and id = :id")
                .param("tenant", tenant.value())
                .param("id", staffId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /** The lines in the shape the amount block is computed from. */
    static List<ReceiptAmounts.Line> amountLines(ChargedOrder order, List<SoldLine> lines) {
        return amountLines(order.snapshot(), lines);
    }

    /** The same, for one share: a share is a complete sale, so its block is computed the same way. */
    static List<ReceiptAmounts.Line> amountLines(ReceiptAmounts.Snapshot snapshot, List<SoldLine> lines) {
        boolean claimPriced = snapshot.eligibleGrossCentavos() > 0;
        List<ReceiptAmounts.Line> amountLines = new ArrayList<>(lines.size());
        for (SoldLine line : lines) {
            amountLines.add(new ReceiptAmounts.Line(line.netCentavos(), line.taxTreatment(),
                    claimPriced && line.claimReachable()));
        }
        return List.copyOf(amountLines);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    /**
     * One order with the calculation it was charged under.
     *
     * @param snapshotId the frozen {@code CHARGE} snapshot, which the receipt row points at
     */
    record ChargedOrder(String orderNumber, Instant placedAt, String tableLabel, String chairLabel,
            OrderStatus status, Instant cancelledAt, UUID snapshotId, ReceiptAmounts.Snapshot snapshot) {
    }

    /**
     * One share of a tab with the calculation it was charged under.
     *
     * @param roundCount how many rounds the bill holds, which the share's receipt prints beside the tab number
     * @param label what the diners call this share, such as "Share 2 of 4" or the chair's own label
     */
    record ChargedShare(int tabNumber, String tableLabel, String label, String chairLabel, long roundCount,
            Instant openedAt, UUID snapshotId, ReceiptAmounts.Snapshot snapshot) {

        /** What the document is headed with: the bill it is a part of, and which part. */
        String documentNumber() {
            return "Tab %d - %s".formatted(tabNumber, label);
        }
    }

    /**
     * One stored line.
     *
     * @param keptDiscountCentavos what the charged calculation kept of the merchant promotions on this line
     * @param retainedDiscountCentavos what a campaign that a statutory claim can never supersede took off it
     */
    record SoldLine(UUID orderItemId, String name, int quantity, long unitPriceCentavos, long lineTotalCentavos,
            long merchantDiscountCentavos, long keptDiscountCentavos, long retainedDiscountCentavos,
            TaxTreatment taxTreatment, boolean statutoryDiscountEligible, boolean rewardLine, boolean bundleLine,
            String promotionLabel, String bundleLabel) {

        /** What the charged calculation worked from: the catalog amount less the discounts it kept. */
        long netCentavos() {
            return Math.subtractExact(lineTotalCentavos, keptDiscountCentavos);
        }

        /** What the line was sold for, which is what the diner's own order page shows. */
        long netLineTotalCentavos() {
            return Math.subtractExact(lineTotalCentavos, merchantDiscountCentavos);
        }

        /** Whether a statutory claim could reach this line at all. */
        boolean claimReachable() {
            return statutoryDiscountEligible && retainedDiscountCentavos == 0 && !rewardLine && !bundleLine;
        }
    }

    /** The claim that priced the order, without the holder's name. */
    record Claim(StatutoryClaimType type, StatutoryClaimStatus status, String maskedIdReference, String idType) {
    }
}
