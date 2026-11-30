package ph.quickdish.api.discount;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.ordering.PricedOrder;

/** Stores encrypted claims and immutable versioned calculations for one tenant's orders. */
@Service
public class StatutoryDiscountService {

    private final StatutoryClaimRepository claims;
    private final CalculationSnapshotRepository snapshots;
    private final ClaimEvidenceCipher evidenceCipher;
    private final StatutoryDiscountCalculator calculator;
    private final JdbcClient jdbc;
    private final Clock clock;

    StatutoryDiscountService(StatutoryClaimRepository claims, CalculationSnapshotRepository snapshots,
            ClaimEvidenceCipher evidenceCipher, JdbcClient jdbc, Clock clock) {
        this.claims = claims;
        this.snapshots = snapshots;
        this.evidenceCipher = evidenceCipher;
        this.calculator = new StatutoryDiscountCalculator();
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public PendingClaim createPending(TenantId tenant, UUID orderId, ClaimEvidence evidence, PricedOrder priced) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(evidence, "evidence");
        Objects.requireNonNull(priced, "priced");
        requireOrder(tenant, orderId);
        if (claims.existsByRestaurantIdAndOrderId(tenant.value(), orderId)) {
            throw new IllegalStateException("This order already has a statutory claim");
        }

        String customerName = required(evidence.customerName(), "customerName");
        String idType = required(evidence.idType(), "idType");
        String idReference = required(evidence.idReference(), "idReference");
        UUID claimId = UUID.randomUUID();
        Instant now = clock.instant();
        ClaimEvidenceCipher.SealedEvidence sealed = evidenceCipher.seal(
                tenant, claimId, customerName, idReference);
        StatutoryClaim claim = claims.saveAndFlush(StatutoryClaim.pending(tenant, claimId, orderId,
                Objects.requireNonNull(evidence.type(), "type"), idType, ClaimEvidenceCipher.mask(idReference),
                sealed, now));
        StatutoryCalculation calculation = calculator.calculate(input(evidence.type(), priced));
        CalculationSnapshot snapshot = snapshots.saveAndFlush(CalculationSnapshot.create(tenant, orderId,
                claim.getId(), claim.getClaimType(), claim.getStatus(), true, calculation, now));
        pointOrderAt(tenant, orderId, snapshot);
        return new PendingClaim(claim.getId(), snapshot.getId(), claim.getVersion(), claim.getStatus(), calculation);
    }

    @Transactional
    public CurrentCalculation createRegularCalculation(TenantId tenant, UUID orderId, PricedOrder priced) {
        CalculationSnapshot snapshot = createRegularSnapshot(tenant, orderId, priced);
        return new CurrentCalculation(snapshot.getId(), null, false, snapshot.calculation());
    }

    @Transactional
    public CalculationSnapshot createRegularSnapshot(TenantId tenant, UUID orderId, PricedOrder priced) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(priced, "priced");
        requireOrder(tenant, orderId);
        StatutoryCalculation calculation = calculator.calculate(input(null, priced));
        CalculationSnapshot snapshot = snapshots.saveAndFlush(CalculationSnapshot.create(tenant, orderId,
                null, null, null, false, calculation, clock.instant()));
        pointOrderAt(tenant, orderId, snapshot);
        return snapshot;
    }

    @Transactional(readOnly = true)
    public Optional<ClaimView> findForOrder(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return claims.findByRestaurantIdAndOrderId(tenant.value(), orderId)
                .map(claim -> toView(tenant, claim, currentSnapshot(tenant, orderId)));
    }

    @Transactional(readOnly = true)
    public Optional<ClaimView> findByClaimId(TenantId tenant, UUID claimId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(claimId, "claimId");
        return claims.findByIdAndRestaurantId(claimId, tenant.value())
                .map(claim -> toView(tenant, claim, currentSnapshot(tenant, claim.getOrderId())));
    }

    @Transactional
    public ClaimView verify(TenantId tenant, UUID claimId, long expectedVersion, UUID actor) {
        return decide(tenant, claimId, expectedVersion, actor, StatutoryClaimStatus.VERIFIED, null);
    }

    @Transactional
    public ClaimView reject(TenantId tenant, UUID claimId, long expectedVersion, UUID actor, String reason) {
        String normalizedReason = required(reason, "reason");
        if (normalizedReason.codePointCount(0, normalizedReason.length()) > 500) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "reason must be at most 500 characters.");
        }
        return decide(tenant, claimId, expectedVersion, actor, StatutoryClaimStatus.REJECTED, normalizedReason);
    }

    private ClaimView decide(TenantId tenant, UUID claimId, long expectedVersion, UUID actor,
            StatutoryClaimStatus target, String reason) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(claimId, "claimId");
        Objects.requireNonNull(actor, "actor");
        StatutoryClaim claim = claims.lockByIdAndRestaurantId(claimId, tenant.value())
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "Discount claim not found."));
        if (claim.getStatus() == target) {
            return toView(tenant, claim, currentSnapshot(tenant, claim.getOrderId()));
        }
        if (claim.getStatus() != StatutoryClaimStatus.PENDING) {
            throw new ApiProblemException(HttpStatus.CONFLICT, "The discount claim already has a decision.");
        }
        if (claim.getVersion() != expectedVersion) {
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "The discount claim changed. Refresh it and try again.");
        }

        StatutoryClaimType calculationType = target == StatutoryClaimStatus.VERIFIED
                ? claim.getClaimType() : null;
        StatutoryCalculation calculation = calculator.calculate(storedInput(calculationType, tenant,
                claim.getOrderId()));
        Instant now = clock.instant();
        if (target == StatutoryClaimStatus.VERIFIED) {
            claim.verify(actor, now);
        } else {
            claim.reject(actor, now, reason);
        }
        claims.saveAndFlush(claim);
        CalculationSnapshot snapshot = snapshots.saveAndFlush(CalculationSnapshot.create(tenant,
                claim.getOrderId(), claim.getId(), claim.getClaimType(), target, false, calculation, now));
        pointOrderAt(tenant, claim.getOrderId(), snapshot);
        return toView(tenant, claim, snapshot);
    }

    private ClaimView toView(TenantId tenant, StatutoryClaim claim, CalculationSnapshot snapshot) {
        ClaimEvidenceCipher.OpenedEvidence evidence = evidenceCipher.open(tenant, claim.getId(),
                claim.sealedName(), claim.sealedIdReference());
        return new ClaimView(claim.getId(), claim.getOrderId(), claim.getClaimType(), claim.getStatus(),
                claim.getVersion(), evidence.customerName(), claim.getIdType(), claim.getIdReferenceMasked(),
                claim.getSubmittedAt(), claim.getDecidedAt(), claim.getDecidedBy(), claim.getRejectionReason(),
                snapshot.getId(), snapshot.isProvisional(), snapshot.calculation());
    }

    private CalculationSnapshot currentSnapshot(TenantId tenant, UUID orderId) {
        UUID snapshotId = currentSnapshotId(tenant, orderId)
                .orElseThrow(() -> new IllegalStateException("Claimed order has no calculation snapshot"));
        return snapshots.findByIdAndRestaurantId(snapshotId, tenant.value())
                .orElseThrow(() -> new IllegalStateException("Current calculation snapshot is missing"));
    }

    @Transactional(readOnly = true)
    public Optional<CurrentCalculation> findCurrentCalculation(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return currentSnapshotId(tenant, orderId).map(snapshotId -> {
            CalculationSnapshot snapshot = snapshots.findByIdAndRestaurantId(snapshotId, tenant.value())
                    .orElseThrow(() -> new IllegalStateException("Current calculation snapshot is missing"));
            return new CurrentCalculation(snapshot.getId(), snapshot.getClaimStatus(), snapshot.isProvisional(),
                    snapshot.calculation());
        });
    }

    private void requireOrder(TenantId tenant, UUID orderId) {
        boolean present = jdbc.sql("select exists(select 1 from orders where restaurant_id = :tenant and id = :id)")
                .param("tenant", tenant.value())
                .param("id", orderId)
                .query(Boolean.class)
                .single();
        if (!present) {
            throw new IllegalArgumentException("The order does not belong to this restaurant");
        }
    }

    private void pointOrderAt(TenantId tenant, UUID orderId, CalculationSnapshot snapshot) {
        int changed = jdbc.sql("""
                update orders
                   set total_centavos = :payable,
                       current_calculation_snapshot_id = :snapshot,
                       updated_at = :updated
                 where restaurant_id = :tenant and id = :orderId
                   and frozen_calculation_snapshot_id is null
                """)
                .param("payable", snapshot.calculation().payableCentavos())
                .param("snapshot", snapshot.getId())
                .param("updated", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .update();
        if (changed != 1) {
            throw new IllegalStateException("The order calculation is frozen");
        }
    }

    private Optional<UUID> currentSnapshotId(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select current_calculation_snapshot_id
                  from orders
                 where restaurant_id = :tenant and id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query(UUID.class)
                .optional();
    }

    private StatutoryCalculationInput storedInput(StatutoryClaimType type, TenantId tenant, UUID orderId) {
        List<StatutoryCalculationInput.Line> lines = jdbc.sql("""
                select line_total_centavos, tax_treatment, statutory_discount_eligible
                  from order_items
                 where restaurant_id = :tenant and order_id = :orderId
                 order by position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((row, number) -> new StatutoryCalculationInput.Line(
                        row.getLong("line_total_centavos"),
                        TaxTreatment.valueOf(row.getString("tax_treatment")),
                        row.getBoolean("statutory_discount_eligible")))
                .list();
        if (lines.isEmpty()) {
            throw new IllegalStateException("Discount claim order has no item snapshots");
        }
        return new StatutoryCalculationInput(type, lines);
    }

    private static StatutoryCalculationInput input(StatutoryClaimType type, PricedOrder priced) {
        List<StatutoryCalculationInput.Line> lines = priced.lines().stream()
                .map(line -> new StatutoryCalculationInput.Line(line.lineTotalCentavos(), line.taxTreatment(),
                        line.statutoryDiscountEligible()))
                .toList();
        return new StatutoryCalculationInput(type, lines);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }

    public record ClaimEvidence(StatutoryClaimType type, String customerName, String idType, String idReference) {
    }

    public record PendingClaim(UUID claimId, UUID snapshotId, long version, StatutoryClaimStatus status,
            StatutoryCalculation calculation) {
    }

    public record CurrentCalculation(UUID snapshotId, StatutoryClaimStatus claimStatus, boolean provisional,
            StatutoryCalculation calculation) {
    }

    public record ClaimView(UUID claimId, UUID orderId, StatutoryClaimType type, StatutoryClaimStatus status,
            long version, String customerName, String idType, String idReferenceMasked, Instant submittedAt,
            Instant decidedAt, UUID decidedBy, String rejectionReason, UUID snapshotId, boolean provisional,
            StatutoryCalculation calculation) {
    }
}
