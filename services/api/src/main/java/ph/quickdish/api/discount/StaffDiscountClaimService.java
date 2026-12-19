package ph.quickdish.api.discount;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.discount.DiscountClaimViews.CalculationView;
import ph.quickdish.api.discount.DiscountClaimViews.ClaimDetail;
import ph.quickdish.api.discount.DiscountClaimViews.ClaimPage;
import ph.quickdish.api.discount.DiscountClaimViews.ClaimSummary;
import ph.quickdish.api.discount.DiscountClaimViews.ItemView;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.identity.StaffPermission;
import ph.quickdish.api.identity.StaffPermissions;

/**
 * The tenant-scoped claim queue, review detail and decisions.
 *
 * <p>Reading the queue and deciding a claim are both counter work: the cashier is the person who inspects the
 * identification. Reading the <em>name</em> on it is not. {@code statutory_claims.customer_name_ciphertext} is
 * sealed for a reason, so the holder's name is masked to a first name and an initial — the shape the masked ID
 * reference already has — unless the caller holds {@code CLAIM_EVIDENCE_READ}, and a request that returns the full
 * name records a {@code CLAIM_EVIDENCE_VIEWED} row. It is one of exactly two reads this product records at all,
 * because a trail of every page view buries the acts that matter.
 */
@Service
public class StaffDiscountClaimService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final String CURRENCY = "PHP";

    private final StatutoryClaimRepository claims;
    private final StatutoryDiscountService discounts;
    private final AuditTrail audit;
    private final JdbcClient jdbc;

    StaffDiscountClaimService(StatutoryClaimRepository claims, StatutoryDiscountService discounts,
            AuditTrail audit, JdbcClient jdbc) {
        this.claims = claims;
        this.discounts = discounts;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    @PreAuthorize("hasAuthority('PERM_DISCOUNT_CLAIM_READ')")
    @Transactional
    public ClaimPage list(StatutoryClaimStatus status, int page, int size) {
        CurrentStaff staff = CurrentStaff.current();
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST,
                    "page must be 0 or more and size between 1 and 100.");
        }
        StatutoryClaimStatus requested = status == null ? StatutoryClaimStatus.PENDING : status;
        Page<StatutoryClaim> result = claims.findByRestaurantIdAndStatus(staff.restaurantId().value(), requested,
                PageRequest.of(page, size, Sort.by(Sort.Order.desc("submittedAt"), Sort.Order.desc("id"))));
        List<ClaimSummary> items = result.getContent().stream()
                .map(claim -> summary(staff.restaurantId(), claim.getId()))
                .toList();
        // One row for the page, not one per claim: the act is "this person read the sealed names", and sixty rows
        // saying so would bury the decisions the trail exists to show.
        if (!items.isEmpty() && mayReadEvidence(staff)) {
            audit.record(AuditEvent.CLAIM_EVIDENCE_VIEWED, null, null, AuditDetails.NONE);
        }
        return new ClaimPage(items, page, size, result.getTotalElements(), result.getTotalPages());
    }

    @PreAuthorize("hasAuthority('PERM_DISCOUNT_CLAIM_READ')")
    @Transactional
    public ClaimDetail get(UUID claimId) {
        CurrentStaff staff = CurrentStaff.current();
        StatutoryDiscountService.ClaimView claim = claimView(staff.restaurantId(), claimId);
        if (mayReadEvidence(staff)) {
            audit.record(AuditEvent.CLAIM_EVIDENCE_VIEWED, claimId, null,
                    AuditDetails.of(AuditEvent.CLAIM_EVIDENCE_VIEWED)
                            .text("claimType", claim.type().name())
                            .build());
        }
        return detail(staff.restaurantId(), claim);
    }

    @PreAuthorize("hasAuthority('PERM_DISCOUNT_CLAIM_DECIDE')")
    @Transactional
    public ClaimDetail verify(UUID claimId, long expectedVersion) {
        CurrentStaff staff = CurrentStaff.current();
        StatutoryDiscountService.ClaimView decided = discounts.verify(staff.restaurantId(), claimId,
                expectedVersion, staff.userId());
        audit.record(AuditEvent.DISCOUNT_CLAIM_VERIFIED, claimId, null,
                AuditDetails.of(AuditEvent.DISCOUNT_CLAIM_VERIFIED)
                        .text("claimType", decided.type().name())
                        .centavos("discountCentavos", decided.calculation().discountCentavos())
                        .build());
        return detail(staff.restaurantId(), decided);
    }

    @PreAuthorize("hasAuthority('PERM_DISCOUNT_CLAIM_DECIDE')")
    @Transactional
    public ClaimDetail reject(UUID claimId, long expectedVersion, String reason) {
        CurrentStaff staff = CurrentStaff.current();
        StatutoryDiscountService.ClaimView decided = discounts.reject(staff.restaurantId(), claimId,
                expectedVersion, staff.userId(), reason);
        // The reason code, never the staff member's free text: the note can name the person on the ID.
        audit.record(AuditEvent.DISCOUNT_CLAIM_REJECTED, claimId, null,
                AuditDetails.of(AuditEvent.DISCOUNT_CLAIM_REJECTED)
                        .text("claimType", decided.type().name())
                        .text("reasonCode", "REJECTED_BY_STAFF")
                        .build());
        return detail(staff.restaurantId(), decided);
    }

    /** True when this member may read the name on the identification rather than its masked form. */
    private static boolean mayReadEvidence(CurrentStaff staff) {
        return StaffPermissions.holds(staff.roles(), StaffPermission.CLAIM_EVIDENCE_READ);
    }

    /**
     * What this caller is actually looking at. A purged claim reads {@code PURGED} whatever the caller holds: the
     * permission decides whether a name may be read, and there is no longer a name.
     */
    private static ClaimEvidenceState evidenceStateFor(CurrentStaff staff,
            StatutoryDiscountService.ClaimView claim) {
        if (claim.evidenceState() == ClaimEvidenceState.PURGED) {
            return ClaimEvidenceState.PURGED;
        }
        return mayReadEvidence(staff) ? ClaimEvidenceState.AVAILABLE : ClaimEvidenceState.MASKED;
    }

    /**
     * The holder's name as this caller may see it: in full for a member who holds {@code CLAIM_EVIDENCE_READ}, and
     * otherwise a first name and an initial, which is enough to match a queue entry to the person at the counter
     * and not enough to copy a register of senior citizens out of the screen.
     */
    private static String nameFor(CurrentStaff staff, String customerName) {
        if (mayReadEvidence(staff) || customerName == null || customerName.isBlank()) {
            return customerName;
        }
        String[] parts = customerName.strip().split("\\s+");
        if (parts.length == 1) {
            return parts[0];
        }
        return parts[0] + " " + Character.toUpperCase(parts[parts.length - 1].charAt(0)) + ".";
    }

    private ClaimSummary summary(TenantId tenant, UUID claimId) {
        StatutoryDiscountService.ClaimView claim = claimView(tenant, claimId);
        // A claim made on a share of a tab names no order, so the review screen is given the bill it belongs
        // to instead: the same three pieces of context, read from the share rather than from an order.
        OrderContext order = claim.orderId() == null ? shareContext(tenant, claim.claimId())
                : orderContext(tenant, claim.orderId());
        return new ClaimSummary(claim.claimId(), claim.orderId(), order.orderNumber(), order.tableNumber(),
                order.chairNumber(), claim.type(), claim.status(), claim.version(),
                nameFor(CurrentStaff.current(), claim.customerName()),
                evidenceStateFor(CurrentStaff.current(), claim),
                claim.idType(), claim.idReferenceMasked(), claim.submittedAt(),
                claim.calculation().payableCentavos(), CURRENCY);
    }

    private ClaimDetail detail(TenantId tenant, StatutoryDiscountService.ClaimView claim) {
        // A claim made on a share of a tab names no order, so the review screen is given the bill it belongs
        // to instead: the same three pieces of context, read from the share rather than from an order.
        OrderContext order = claim.orderId() == null ? shareContext(tenant, claim.claimId())
                : orderContext(tenant, claim.orderId());
        SnapshotContext snapshot = snapshotContext(tenant, claim.snapshotId());
        CalculationView calculation = new CalculationView(snapshot.calculationVersion(), snapshot.policyVersion(),
                claim.provisional(), claim.calculation().grossCentavos(),
                claim.calculation().merchantDiscountCentavos(),
                claim.calculation().postPromotionGrossCentavos(),
                claim.calculation().eligibleGrossCentavos(), claim.calculation().eligibleBaseCentavos(),
                claim.calculation().vatExemptCentavos(), claim.calculation().discountCentavos(),
                claim.calculation().nonEligibleCentavos(), claim.calculation().payableCentavos(),
                claim.selection());
        return new ClaimDetail(claim.claimId(), claim.orderId(), order.orderNumber(), order.tableNumber(),
                order.chairNumber(), claim.type(), claim.status(), claim.version(),
                nameFor(CurrentStaff.current(), claim.customerName()),
                evidenceStateFor(CurrentStaff.current(), claim),
                claim.idType(), claim.idReferenceMasked(), claim.submittedAt(), claim.decidedAt(), claim.decidedBy(),
                claim.rejectionReason(), claim.calculation().payableCentavos(), calculation,
                claim.orderId() == null ? shareItems(tenant, claim.claimId())
                        : items(tenant, claim.orderId()), CURRENCY);
    }

    private StatutoryDiscountService.ClaimView claimView(TenantId tenant, UUID claimId) {
        return discounts.findByClaimId(tenant, claimId)
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "Discount claim not found."));
    }

    /**
     * The bill one share-subject claim belongs to, in the three fields the screen shows for an order: the tab and
     * which share of it, the table, and the chair when a seat split named one.
     */
    private OrderContext shareContext(TenantId tenant, UUID claimId) {
        return jdbc.sql("""
                select t.tab_number, t.table_label, s.label, s.chair_label
                  from statutory_claims c
                  join tab_shares s on s.restaurant_id = c.restaurant_id and s.id = c.tab_share_id
                  join tabs t on t.restaurant_id = s.restaurant_id and t.id = s.tab_id
                 where c.restaurant_id = :tenant and c.id = :claimId
                """)
                .param("tenant", tenant.value())
                .param("claimId", claimId)
                .query((row, number) -> new OrderContext(
                        "Tab %d - %s".formatted(row.getInt("tab_number"), row.getString("label")),
                        row.getString("table_label"), row.getString("chair_label")))
                .optional()
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "Discount claim not found."));
    }

    /** The food one claimed share paid for, which is what a member of staff compares the identification to. */
    private List<ItemView> shareItems(TenantId tenant, UUID claimId) {
        return jdbc.sql("""
                select i.product_name, coalesce(si.quantity, i.quantity) as quantity, si.gross_centavos,
                       si.tax_treatment, si.statutory_discount_eligible
                  from statutory_claims c
                  join tab_share_items si on si.restaurant_id = c.restaurant_id and si.share_id = c.tab_share_id
                  join order_items i on i.restaurant_id = si.restaurant_id and i.order_id = si.order_id
                       and i.id = si.order_item_id
                  join orders o on o.restaurant_id = si.restaurant_id and o.id = si.order_id
                 where c.restaurant_id = :tenant and c.id = :claimId
                 order by o.tab_round_sequence, i.position
                """)
                .param("tenant", tenant.value())
                .param("claimId", claimId)
                .query((row, number) -> new ItemView(row.getString("product_name"), row.getInt("quantity"),
                        row.getLong("gross_centavos"), TaxTreatment.valueOf(row.getString("tax_treatment")),
                        row.getBoolean("statutory_discount_eligible")))
                .list();
    }

    private OrderContext orderContext(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select order_number, table_label, chair_label
                  from orders
                 where restaurant_id = :tenant and id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((row, number) -> new OrderContext(row.getString("order_number"),
                        row.getString("table_label"), row.getString("chair_label")))
                .optional()
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "Discount claim not found."));
    }

    private SnapshotContext snapshotContext(TenantId tenant, UUID snapshotId) {
        return jdbc.sql("""
                select calculation_version, policy_version
                  from calculation_snapshots
                 where restaurant_id = :tenant and id = :snapshotId
                """)
                .param("tenant", tenant.value())
                .param("snapshotId", snapshotId)
                .query((row, number) -> new SnapshotContext(row.getString("calculation_version"),
                        row.getString("policy_version")))
                .single();
    }

    private List<ItemView> items(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select product_name, quantity, line_total_centavos, tax_treatment,
                       statutory_discount_eligible
                  from order_items
                 where restaurant_id = :tenant and order_id = :orderId
                 order by position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((row, number) -> new ItemView(row.getString("product_name"), row.getInt("quantity"),
                        row.getLong("line_total_centavos"), TaxTreatment.valueOf(row.getString("tax_treatment")),
                        row.getBoolean("statutory_discount_eligible")))
                .list();
    }

    private record OrderContext(String orderNumber, String tableNumber, String chairNumber) {
    }

    private record SnapshotContext(String calculationVersion, String policyVersion) {
    }
}
