package ph.quickdish.api.discount;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.ordering.PricedOrder;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionPolicy;
import ph.quickdish.api.promotion.PromotionReservationService;
import ph.quickdish.api.promotion.PromotionReservationService.ReleaseReason;
import ph.quickdish.api.tenant.PrivacyPolicyStore;
import ph.quickdish.api.tenant.RestaurantDirectory;
import ph.quickdish.api.tenant.VatRegistration;

/** Stores encrypted claims and immutable versioned calculations for one tenant's orders. */
@Service
public class StatutoryDiscountService {

    /** The {@code order_items.source} value of a line a merchant campaign added. */
    private static final String REWARD_SOURCE = "PROMOTION_REWARD";

    /** The stable slug a client branches on when the privacy notice was not acknowledged. */
    private static final String CONSENT_REQUIRED = "consent-required";

    /**
     * What a pre-program consent row records as the version displayed, because no notice was displayed at all.
     * It is not a notice version and is never rendered; it is the honest value for the column, and it is what makes
     * the pre-program history countable rather than indistinguishable from a real acknowledgement.
     */
    private static final String NO_NOTICE_DISPLAYED = "NONE_DISPLAYED";

    private static final Logger LOG = LoggerFactory.getLogger(StatutoryDiscountService.class);

    private final StatutoryClaimRepository claims;
    private final CalculationSnapshotRepository snapshots;
    private final OrderDiscountSelectionRepository selections;
    private final ClaimEvidenceCipher evidenceCipher;
    private final StatutoryDiscountCalculator calculator;
    private final BestEligibleDiscountSelector selector;
    private final RefundCalculator refundCalculator;
    private final PromotionReservationService reservations;
    private final RestaurantDirectory restaurants;
    private final PrivacyPolicyStore policies;
    private final ClaimEvidenceCustody custody;
    private final ApplicationEventPublisher events;
    private final EntityManager entityManager;
    private final JdbcClient jdbc;
    private final Clock clock;

    StatutoryDiscountService(StatutoryClaimRepository claims, CalculationSnapshotRepository snapshots,
            OrderDiscountSelectionRepository selections, ClaimEvidenceCipher evidenceCipher,
            BestEligibleDiscountSelector selector, PromotionReservationService reservations,
            RestaurantDirectory restaurants, PrivacyPolicyStore policies, ClaimEvidenceCustody custody,
            ApplicationEventPublisher events, EntityManager entityManager, JdbcClient jdbc, Clock clock) {
        this.policies = policies;
        this.custody = custody;
        this.events = events;
        this.claims = claims;
        this.snapshots = snapshots;
        this.selections = selections;
        this.evidenceCipher = evidenceCipher;
        this.calculator = new StatutoryDiscountCalculator();
        this.selector = selector;
        this.refundCalculator = new RefundCalculator(selector);
        this.reservations = reservations;
        this.restaurants = restaurants;
        this.entityManager = entityManager;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * The provisional calculation and selection of a claimed order, derived entirely from the rows checkout has
     * just written. Flushes first, so the lines, applications and adjustments of this transaction are visible to
     * the projections the candidates are built from.
     *
     * <p>No capacity moves here: a merchant application the statutory benefit would supersede stays reserved while
     * the claim is pending, because a rejection must still be able to grant it in full.
     */
    @Transactional
    public PendingClaim createPending(TenantId tenant, UUID orderId, ClaimEvidence evidence) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(evidence, "evidence");
        requireOrder(tenant, orderId);
        if (claims.existsByRestaurantIdAndOrderId(tenant.value(), orderId)) {
            throw new IllegalStateException("This order already has a statutory claim");
        }

        String customerName = required(evidence.customerName(), "customerName");
        String idType = required(evidence.idType(), "idType");
        String idReference = required(evidence.idReference(), "idReference");
        UUID claimId = UUID.randomUUID();
        Instant now = clock.instant();
        ClaimEvidenceCustody.Consent consent = resolveConsent(tenant, evidence.consent(), now);
        ClaimEvidenceCipher.SealedEvidence sealed = evidenceCipher.seal(
                tenant, claimId, customerName, idReference);
        StatutoryClaim claim = claims.saveAndFlush(StatutoryClaim.pending(tenant, claimId, orderId,
                Objects.requireNonNull(evidence.type(), "type"), preferenceOf(evidence), idType,
                ClaimEvidenceCipher.mask(idReference), sealed, now));
        custody.recordConsent(tenant, claimId, consent, now);

        entityManager.flush();
        VatRegistration registration = restaurants.vatRegistration(tenant);
        SelectionInput facts = selectionFacts(tenant, orderId, claim.getClaimType(), claim.getStatus(),
                claim.getCustomerPreference(), TaxProfile.of(registration));
        DiscountSelection selection = selector.select(facts);
        CalculationSnapshot snapshot = snapshots.saveAndFlush(CalculationSnapshot.create(tenant, orderId,
                claim.getId(), claim.getClaimType(), claim.getStatus(), true,
                facts.applications().isEmpty() ? null : PromotionPolicy.VERSION, selection.selected(),
                registration, now));
        RecordedDiscountSelection recorded = storeSelection(tenant, orderId, snapshot, claim.getId(), selection,
                claim.getCustomerPreference(), true, now);
        pointOrderAt(tenant, orderId, snapshot);
        return new PendingClaim(claim.getId(), snapshot.getId(), claim.getVersion(), claim.getStatus(),
                selection.selected(), recorded);
    }

    /** The calculation of an order no merchant promotion touched. */
    @Transactional
    public CurrentCalculation createRegularCalculation(TenantId tenant, UUID orderId, PricedOrder priced) {
        return createRegularCalculation(tenant, orderId, priced, MerchantAdjustment.none());
    }

    @Transactional
    public CurrentCalculation createRegularCalculation(TenantId tenant, UUID orderId, PricedOrder priced,
            MerchantAdjustment merchant) {
        CalculationSnapshot snapshot = createRegularSnapshot(tenant, orderId, priced, merchant);
        return new CurrentCalculation(snapshot.getId(), null, false, snapshot.calculation(), null);
    }

    @Transactional
    public CalculationSnapshot createRegularSnapshot(TenantId tenant, UUID orderId, PricedOrder priced) {
        return createRegularSnapshot(tenant, orderId, priced, MerchantAdjustment.none());
    }

    @Transactional
    public CalculationSnapshot createRegularSnapshot(TenantId tenant, UUID orderId, PricedOrder priced,
            MerchantAdjustment merchant) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(priced, "priced");
        Objects.requireNonNull(merchant, "merchant");
        requireOrder(tenant, orderId);
        VatRegistration registration = restaurants.vatRegistration(tenant);
        StatutoryCalculation calculation = calculator
                .calculate(input(null, priced, merchant, TaxProfile.of(registration)))
                .withMerchantDiscount(merchant.merchantDiscountCentavos());
        CalculationSnapshot snapshot = snapshots.saveAndFlush(CalculationSnapshot.create(tenant, orderId,
                null, null, null, false, merchant.policyVersion(), calculation, registration, clock.instant()));
        pointOrderAt(tenant, orderId, snapshot);
        return snapshot;
    }

    /**
     * Closes the claim of an order that will never be paid. A claim waiting for verification becomes
     * {@code CANCELLED}; a claim a member of staff already decided keeps that decision. No calculation is written,
     * because an unpaid order's stored calculations are history, not an amount anyone owes.
     *
     * @return true when this call cancelled a pending claim
     */
    @Transactional
    public boolean cancelPendingClaim(TenantId tenant, UUID orderId, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(now, "now");
        return claims.findByRestaurantIdAndOrderId(tenant.value(), orderId)
                .filter(claim -> claim.getStatus() == StatutoryClaimStatus.PENDING)
                .map(claim -> {
                    claim.cancel(now);
                    claims.saveAndFlush(claim);
                    return true;
                })
                .orElse(false);
    }

    // ------------------------------------------------------------------------------ shares of a tab

    /**
     * Prices one unclaimed share of a tab. The share's allocated lines are already the shape a statutory
     * calculation line has — a gross amount, a tax treatment and an eligibility flag — so the audited arithmetic
     * needs no change at all; only the subject does.
     *
     * <p>It writes nothing. A plan's shares are only well defined relative to each other (the service charge is
     * computed on the tab's post-discount total, and a claim on one share moves that total), so every share is
     * priced first and the rows are written once the amounts are final — which is also the order the foreign keys
     * require, since a snapshot names its share.
     *
     * @param netLines the share's lines with the merchant promotion already deducted
     * @param merchant the share's allocated merchant discount, which the snapshot must carry for
     *        {@code calculation_snapshots_payable_reconciles} to hold
     */
    public StatutoryCalculation priceRegularShare(TenantId tenant, List<StatutoryCalculationInput.Line> netLines,
            MerchantAdjustment merchant) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(netLines, "netLines");
        Objects.requireNonNull(merchant, "merchant");
        TaxProfile profile = TaxProfile.of(restaurants.vatRegistration(tenant));
        return calculator.calculate(new StatutoryCalculationInput(null, netLines, profile))
                .withMerchantDiscount(merchant.merchantDiscountCentavos());
    }

    /**
     * Prices one claimed share through the same best-eligible selection a claimed order goes through: the
     * restaurant's promotion and the statutory benefit on one eligible amount are alternatives, never a stack, so
     * the claimant gets the better lawful outcome and never both. Writes nothing, for the reason above.
     *
     * @param facts the share's own scaled facts: one line per allocation row, and the rounds' promotion
     *        applications and adjustments scaled onto this share's weights, so the merchant candidate is the
     *        promotion this diner actually received
     * @throws UnlawfulDiscountPreferenceException when the payer asked to keep a promotion the law does not let
     *         them keep, which is the same refusal a claimed order raises
     */
    public DiscountSelection priceClaimedShare(TenantId tenant, SelectionFacts facts, StatutoryClaimType claimType,
            DiscountPreference preference) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(facts, "facts");
        Objects.requireNonNull(claimType, "claimType");
        TaxProfile profile = TaxProfile.of(restaurants.vatRegistration(tenant));
        return selector.select(new SelectionInput(claimType, StatutoryClaimStatus.PENDING,
                preference == null ? DiscountPreference.BEST : preference, facts.lines(), facts.applications(),
                facts.adjustments(), profile));
    }

    /**
     * Writes the calculation of one unclaimed share, already priced by {@link #priceRegularShare}. It runs in the
     * caller's transaction and points at no order: a share's snapshot has {@code tab_share_id} set and
     * {@code order_id} null, which is the honest statement that this money prices a part of a bill rather than one
     * order.
     *
     * @return the snapshot the share then points at
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID recordRegularShareCalculation(TenantId tenant, UUID shareId, StatutoryCalculation calculation,
            String promotionPolicyVersion) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        Objects.requireNonNull(calculation, "calculation");
        CalculationSnapshot snapshot = snapshots.saveAndFlush(CalculationSnapshot.createForShare(tenant, shareId,
                null, null, null, false, promotionPolicyVersion, calculation,
                restaurants.vatRegistration(tenant), clock.instant()));
        return snapshot.getId();
    }

    /** The claim and the calculation one claimed share was priced under. */
    public record ClaimedShare(UUID claimId, UUID snapshotId, StatutoryClaimStatus status,
            RecordedDiscountSelection selection) {
    }

    /**
     * Writes the claim, the calculation and the recorded decision of one claimed share, already priced by
     * {@link #priceClaimedShare}. The claim is created {@code PENDING} and the snapshot provisional, exactly as a
     * claimed order's is, so a member of staff still reviews the evidence before the share may be paid.
     *
     * @return the claim and snapshot the share then points at
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ClaimedShare recordClaimedShareCalculation(TenantId tenant, UUID shareId, DiscountSelection selection,
            ClaimEvidence evidence, String promotionPolicyVersion) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(evidence, "evidence");
        String customerName = required(evidence.customerName(), "customerName");
        String idType = required(evidence.idType(), "idType");
        String idReference = required(evidence.idReference(), "idReference");
        UUID claimId = UUID.randomUUID();
        Instant now = clock.instant();
        ClaimEvidenceCustody.Consent consent = resolveConsent(tenant, evidence.consent(), now);
        ClaimEvidenceCipher.SealedEvidence sealed = evidenceCipher.seal(tenant, claimId, customerName,
                idReference);
        StatutoryClaim claim = claims.saveAndFlush(StatutoryClaim.pendingForShare(tenant, claimId, shareId,
                Objects.requireNonNull(evidence.type(), "type"), preferenceOf(evidence), idType,
                ClaimEvidenceCipher.mask(idReference), sealed, now));
        custody.recordConsent(tenant, claimId, consent, now);
        VatRegistration registration = restaurants.vatRegistration(tenant);
        CalculationSnapshot snapshot = snapshots.saveAndFlush(CalculationSnapshot.createForShare(tenant, shareId,
                claim.getId(), claim.getClaimType(), claim.getStatus(), true, promotionPolicyVersion,
                selection.selected(), registration, now));
        RecordedDiscountSelection recorded = recordedSelection(selection, claim.getCustomerPreference(), true);
        selections.saveAndFlush(OrderDiscountSelection.createForShare(tenant, shareId, snapshot.getId(),
                claim.getId(), recorded, selection.keptMerchantDiscountCentavos(), now));
        return new ClaimedShare(claim.getId(), snapshot.getId(), claim.getStatus(), recorded);
    }

    /** The claim made on one share, with the calculation that share was charged under. */
    @Transactional(readOnly = true)
    public Optional<ClaimView> findForShare(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        return claims.findByRestaurantIdAndTabShareId(tenant.value(), shareId)
                .map(claim -> toShareView(tenant, claim));
    }

    /**
     * Prices what one share still owes after a refund of it, and writes it as a {@code REFUND_REMAINDER} snapshot
     * of that share. Every share refund is priced this way — by amount, from the share's charged snapshot — and
     * never by re-scaling its stored lines: a whole-bill or even share holds a fraction of a unit, which
     * {@code RefundCalculator.lineGrossCentavos} refuses, and a per-unit re-scale of a 1/N portion has no exact
     * answer.
     *
     * @param previousSnapshotId the chain head: the resulting snapshot of the newest refund of this share's
     *        payment that is not {@code FAILED}, or the share's charged snapshot when it has none
     * @throws IllegalStateException when a component bound or the remainder identity fails, which writes nothing
     *         and allows no provider call
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public RefundRemainder recordRefundRemainderForShare(TenantId tenant, UUID shareId, UUID previousSnapshotId,
            long amountCentavos, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        Objects.requireNonNull(previousSnapshotId, "previousSnapshotId");
        Objects.requireNonNull(now, "now");
        CalculationSnapshot previous = snapshot(tenant, previousSnapshotId);
        if (!shareId.equals(previous.getTabShareId())) {
            throw new IllegalArgumentException("The previous snapshot belongs to another share");
        }
        RefundCalculator.RefundComponents refund;
        try {
            refund = refundCalculator.priceShare(previous.calculation(), amountCentavos);
        } catch (IllegalStateException broken) {
            LOG.error("A share refund calculation failed its own check assertion={}", broken.getMessage());
            throw broken;
        }
        CalculationSnapshot remainder = snapshots.saveAndFlush(CalculationSnapshot.refundRemainderForShare(tenant,
                shareId, previous.getClaimId(), previous.getClaimType(), previous.getClaimStatus(),
                previous.getPromotionPolicyVersion(), previous.getCalculationVersion(),
                previous.getPolicyVersion(), refund.remainder(), previous.getVatRegistration(), now));
        return new RefundRemainder(remainder.getId(), refund.amountCentavos(), refund.grossCentavos(),
                refund.merchantDiscountCentavos(), refund.vatExemptCentavos(),
                refund.statutoryDiscountCentavos());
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
        if (claim.getTabShareId() != null) {
            return decideShare(tenant, claim, actor, target, reason);
        }

        // The stored lines record what the order was sold with. A decision selects between two candidates derived
        // from them - the merchant promotions, or the statutory benefit on the same eligible amount - and a
        // statutory selection may supersede a merchant application that competed with it.
        // The registration the order was priced under at checkout, not the restaurant's current one: a decision
        // reprices the same order the diner was quoted, so a tax setting changed since then must not move it.
        VatRegistration registration = currentSnapshot(tenant, claim.getOrderId()).getVatRegistration();
        SelectionInput facts = selectionFacts(tenant, claim.getOrderId(), claim.getClaimType(), target,
                claim.getCustomerPreference(), TaxProfile.of(registration));
        DiscountSelection selection = selector.select(facts);
        Instant now = clock.instant();
        if (target == StatutoryClaimStatus.VERIFIED) {
            claim.verify(actor, now);
        } else {
            claim.reject(actor, now, reason);
        }
        claims.saveAndFlush(claim);
        CalculationSnapshot snapshot = snapshots.saveAndFlush(CalculationSnapshot.create(tenant,
                claim.getOrderId(), claim.getId(), claim.getClaimType(), target, false,
                storedPromotionPolicyVersion(tenant, claim.getOrderId()), selection.selected(), registration,
                now));
        storeSelection(tenant, claim.getOrderId(), snapshot, claim.getId(), selection,
                claim.getCustomerPreference(), false, now);
        pointOrderAt(tenant, claim.getOrderId(), snapshot);
        if (selection.selectedOption() == DiscountSelectionOption.STATUTORY
                && !selection.supersededApplicationIds().isEmpty()) {
            reservations.releaseApplications(tenant, claim.getOrderId(), selection.supersededApplicationIds(),
                    ReleaseReason.SUPERSEDED, now);
        }
        return toView(tenant, claim, snapshot);
    }

    /**
     * Decides the claim of one share of a tab. It is deliberately not the order path: a split plan's total is
     * frozen and its shares must sum to it, so a share is never repriced after it is written.
     *
     * <p>A <strong>verification</strong> therefore writes the same calculation again, as a final snapshot the
     * share then points at: the selector treats a pending claim like a verified one, so a verification settles on
     * exactly the numbers the plan already froze, and confirming the evidence is the whole of what it changes.
     *
     * <p>A <strong>rejection</strong> would raise the claimant's payable, which the frozen plan cannot express. It
     * publishes {@link StatutoryClaimRejectedEvent} instead, which the tab feature handles in this same
     * transaction by voiding every unpaid share, cancelling the plan and reopening the tab, so the diners split
     * again at the undiscounted price and nobody is ever charged above the figure their page showed them.
     */
    private ClaimView decideShare(TenantId tenant, StatutoryClaim claim, UUID actor,
            StatutoryClaimStatus target, String reason) {
        UUID shareId = claim.getTabShareId();
        CalculationSnapshot charged = snapshots
                .findFirstByRestaurantIdAndTabShareIdOrderByCreatedAtDesc(tenant.value(), shareId)
                .orElseThrow(() -> new IllegalStateException("A claimed share has no calculation snapshot"));
        Instant now = clock.instant();
        if (target == StatutoryClaimStatus.VERIFIED) {
            claim.verify(actor, now);
        } else {
            claim.reject(actor, now, reason);
        }
        claims.saveAndFlush(claim);
        CalculationSnapshot decided = snapshots.saveAndFlush(CalculationSnapshot.createForShare(tenant, shareId,
                claim.getId(), claim.getClaimType(), target, false, charged.getPromotionPolicyVersion(),
                charged.calculation(), charged.getVatRegistration(), now));
        RecordedDiscountSelection stored = storedSelection(tenant, charged.getId());
        if (stored != null) {
            selections.saveAndFlush(OrderDiscountSelection.createForShare(tenant, shareId, decided.getId(),
                    claim.getId(), new RecordedDiscountSelection(stored.selectionVersion(),
                            stored.selectedOption(), stored.reason(), stored.merchantPayableCentavos(),
                            stored.statutoryPayableCentavos(), stored.merchantDiscountForgoneCentavos(),
                            stored.statutoryBenefitForgoneCentavos(), stored.excludedRewardLineCount(), false,
                            stored.customerPreference()),
                    charged.calculation().merchantDiscountCentavos(), now));
        }
        if (target == StatutoryClaimStatus.REJECTED) {
            LOG.info("A share's statutory claim was rejected, so its split plan is voided shareIndexKnown=false");
            events.publishEvent(new StatutoryClaimRejectedEvent(tenant, claim.getId(), shareId, now));
        }
        return toShareView(tenant, claim);
    }

    private ClaimView toView(TenantId tenant, StatutoryClaim claim, CalculationSnapshot snapshot) {
        return new ClaimView(claim.getId(), claim.getOrderId(), claim.getClaimType(), claim.getStatus(),
                claim.getVersion(), openName(tenant, claim), claim.getIdType(), claim.getIdReferenceMasked(),
                claim.getSubmittedAt(), claim.getDecidedAt(), claim.getDecidedBy(), claim.getRejectionReason(),
                snapshot.getId(), snapshot.isProvisional(), snapshot.calculation(),
                storedSelection(tenant, snapshot.getId()), claim.evidenceState(), claim.getEvidencePurgedAt());
    }

    /**
     * The claimant's name, or null on a claim whose evidence was purged. Nothing is decrypted in that case: the
     * sealed value is gone, and a reader that asked for it would have thrown inside the getter.
     */
    private String openName(TenantId tenant, StatutoryClaim claim) {
        return claim.sealedName()
                .map(sealed -> evidenceCipher.openName(tenant, claim.getId(), sealed))
                .orElse(null);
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
                    snapshot.calculation(), storedSelection(tenant, snapshot.getId()));
        });
    }

    /**
     * Prices what this order still owes after one refund, writes it as a {@code REFUND_REMAINDER} snapshot of the
     * order, and returns it together with the refund's own components. Runs in the caller's transaction
     * ({@code MANDATORY}), writes no {@code order_discount_selections} row and never moves the order's frozen or
     * current snapshot pointer: what was charged is history.
     *
     * @param previousSnapshotId the chain head: the resulting snapshot of the newest refund of this payment that
     *        is not {@code FAILED}, or the order's frozen snapshot when it has none
     * @param remaining units left per {@code order_items.id} after this refund, every line of the order present
     *        (line mode); null in amount mode and for a full refund
     * @param amountCentavos the staff-named amount (amount mode); null in line mode. A full refund passes the
     *        previous remainder's payable here, which is taken exactly, so the remainder is all zeros
     * @throws ApiProblemException {@code 409 refund-calculation-unavailable} when the order's stored discount
     *         selection is missing, or a stored line total cannot be divided into units, so the charged price
     *         cannot be reproduced and an operator has to look at it
     * @throws IllegalStateException when the starting-point self-check, a component bound or a remainder identity
     *         fails: no row is written and no provider may be called
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public RefundRemainder recordRefundRemainder(TenantId tenant, UUID orderId, UUID previousSnapshotId,
            Map<UUID, Integer> remaining, Long amountCentavos, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(previousSnapshotId, "previousSnapshotId");
        Objects.requireNonNull(now, "now");
        if ((remaining == null) == (amountCentavos == null)) {
            throw new IllegalArgumentException("A refund is priced either by its remaining lines or by its amount");
        }

        RefundedOrder order = refundedOrder(tenant, orderId);
        CalculationSnapshot previous = snapshot(tenant, previousSnapshotId);
        if (!previous.getOrderId().equals(orderId)) {
            throw new IllegalArgumentException("The previous snapshot belongs to another order");
        }
        CalculationSnapshot charged = snapshot(tenant, order.chargedSnapshotId());
        DiscountSelectionOption selectedOption = chargedOption(tenant, order, charged);

        RefundCalculator.RefundComponents refund;
        try {
            // Priced under the registration the sale was charged under, which the charged snapshot froze.
            refund = refundCalculator.price(orderFacts(tenant, orderId), charged.calculation(),
                    previous.calculation(), previous.getClaimType(), selectedOption, remaining, amountCentavos,
                    TaxProfile.of(charged.getVatRegistration()));
        } catch (ApiProblemException unavailable) {
            LOG.error("A refund cannot be priced order={} problem={}", order.orderNumber(),
                    unavailable.problemCode());
            throw unavailable;
        } catch (IllegalStateException broken) {
            LOG.error("A refund calculation failed its own check order={} assertion={}", order.orderNumber(),
                    broken.getMessage());
            throw broken;
        }

        CalculationSnapshot remainder = snapshots.saveAndFlush(CalculationSnapshot.refundRemainder(tenant, orderId,
                previous.getClaimId(), previous.getClaimType(), previous.getClaimStatus(),
                previous.getPromotionPolicyVersion(), previous.getCalculationVersion(),
                previous.getPolicyVersion(), refund.remainder(), charged.getVatRegistration(), now));
        return new RefundRemainder(remainder.getId(), refund.amountCentavos(), refund.grossCentavos(),
                refund.merchantDiscountCentavos(), refund.vatExemptCentavos(),
                refund.statutoryDiscountCentavos());
    }

    /**
     * The option the order was charged under, which a refund reproduces and never re-decides. An order with no
     * claim was priced by the merchant candidate; a claimed order whose selection row is missing cannot be priced
     * at all, because the only honest statement is that we cannot tell which of two lawful prices the diner paid.
     */
    private DiscountSelectionOption chargedOption(TenantId tenant, RefundedOrder order,
            CalculationSnapshot charged) {
        if (charged.getClaimId() == null) {
            return DiscountSelectionOption.MERCHANT;
        }
        RecordedDiscountSelection stored = storedSelection(tenant, charged.getId());
        if (stored == null) {
            LOG.error("A claimed order has no stored discount selection, so it cannot be refunded order={}",
                    order.orderNumber());
            throw RefundCalculator.calculationUnavailable();
        }
        return stored.selectedOption();
    }

    private CalculationSnapshot snapshot(TenantId tenant, UUID snapshotId) {
        return snapshots.findByIdAndRestaurantId(snapshotId, tenant.value())
                .orElseThrow(() -> new IllegalStateException("A calculation snapshot of the order is missing"));
    }

    /** The order being refunded, with the snapshot it was charged under. */
    private RefundedOrder refundedOrder(TenantId tenant, UUID orderId) {
        RefundedOrder order = jdbc.sql("""
                select o.order_number, o.frozen_calculation_snapshot_id
                  from orders o
                 where o.restaurant_id = :tenant and o.id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((row, number) -> new RefundedOrder(row.getString("order_number"),
                        row.getObject("frozen_calculation_snapshot_id", UUID.class)))
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("The order does not belong to this restaurant"));
        if (order.chargedSnapshotId() == null) {
            throw new IllegalStateException("A refunded order has no charged calculation snapshot");
        }
        return order;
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

    /**
     * Points the order at its new calculation, and recomputes the service charge from the rate the order
     * snapshotted at creation. This is the one writer of both amounts, which is why they can never disagree: a
     * claim that is verified or rejected moves the payable, and the charge on it moves with it. It is guarded by
     * {@code frozen_calculation_snapshot_id is null}, so once payment has started neither amount can move.
     */
    private void pointOrderAt(TenantId tenant, UUID orderId, CalculationSnapshot snapshot) {
        long payable = snapshot.calculation().payableCentavos();
        int changed = jdbc.sql("""
                update orders
                   set total_centavos = :payable,
                       service_charge_centavos = :serviceCharge,
                       current_calculation_snapshot_id = :snapshot,
                       updated_at = :updated
                 where restaurant_id = :tenant and id = :orderId
                   and frozen_calculation_snapshot_id is null
                """)
                .param("payable", payable)
                .param("serviceCharge", ServiceCharge.on(payable, serviceChargeRate(tenant, orderId)))
                .param("snapshot", snapshot.getId())
                .param("updated", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .update();
        if (changed != 1) {
            throw new IllegalStateException("The order calculation is frozen");
        }
    }

    /** The rate the order snapshotted when it was created, which is never the restaurant's current one. */
    private int serviceChargeRate(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select service_charge_rate_bp
                  from orders
                 where restaurant_id = :tenant and id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query(Integer.class)
                .optional()
                .orElse(0);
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

    /**
     * Writes the selection row of one snapshot and returns the same decision in the shape the responses carry, so
     * a stored row and the response that publishes it cannot disagree.
     *
     * @param preference the claim's own recorded preference, copied onto the row so no reader of a selection has
     *        to join the claim to learn whose choice the outcome was
     * @param provisional the writing path's own flag: true at checkout, false at a claim decision
     */
    private RecordedDiscountSelection storeSelection(TenantId tenant, UUID orderId, CalculationSnapshot snapshot,
            UUID claimId, DiscountSelection selection, DiscountPreference preference, boolean provisional,
            Instant now) {
        RecordedDiscountSelection recorded = recordedSelection(selection, preference, provisional);
        selections.saveAndFlush(OrderDiscountSelection.create(tenant, orderId, snapshot.getId(), claimId,
                recorded, selection.keptMerchantDiscountCentavos(), now));
        return recorded;
    }

    /** The decision in the shape both a stored row and a response carry, so the two cannot disagree. */
    private static RecordedDiscountSelection recordedSelection(DiscountSelection selection,
            DiscountPreference preference, boolean provisional) {
        return new RecordedDiscountSelection(StatutoryPolicy.SELECTION_VERSION, selection.selectedOption(),
                selection.reason(), selection.merchantCandidate().payableCentavos(),
                selection.statutoryCandidate().payableCentavos(), selection.merchantDiscountForgoneCentavos(),
                selection.statutoryBenefitForgoneCentavos(), selection.excludedRewardLineCount(), provisional,
                preference);
    }

    /**
     * The claim of one share with the calculation that share points at. The share's own row holds that pointer,
     * so this reads it from the snapshot rather than from an order, which a share does not have.
     */
    private ClaimView toShareView(TenantId tenant, StatutoryClaim claim) {
        CalculationSnapshot snapshot = snapshots
                .findFirstByRestaurantIdAndTabShareIdOrderByCreatedAtDesc(tenant.value(), claim.getTabShareId())
                .orElseThrow(() -> new IllegalStateException("A claimed share has no calculation snapshot"));
        return new ClaimView(claim.getId(), null, claim.getClaimType(), claim.getStatus(), claim.getVersion(),
                openName(tenant, claim), claim.getIdType(), claim.getIdReferenceMasked(), claim.getSubmittedAt(),
                claim.getDecidedAt(), claim.getDecidedBy(), claim.getRejectionReason(), snapshot.getId(),
                snapshot.isProvisional(), snapshot.calculation(), storedSelection(tenant, snapshot.getId()),
                claim.evidenceState(), claim.getEvidencePurgedAt());
    }

    /** The stored selection of one snapshot, or null for a snapshot written before this calculation version. */
    private RecordedDiscountSelection storedSelection(TenantId tenant, UUID snapshotId) {
        return selections.findByRestaurantIdAndSnapshotId(tenant.value(), snapshotId)
                .map(OrderDiscountSelection::selection)
                .orElse(null);
    }

    /**
     * Everything the selection of one claimed order is a function of, in the audited shape a stored selection
     * records. It is one line over {@link #orderFacts(TenantId, UUID)}: the per-line keys a refund needs have no
     * meaning for a selection, so this path ignores them.
     */
    private SelectionInput selectionFacts(TenantId tenant, UUID orderId, StatutoryClaimType claimType,
            StatutoryClaimStatus claimStatus, DiscountPreference preference, TaxProfile taxProfile) {
        SelectionFacts facts = orderFacts(tenant, orderId).facts();
        return new SelectionInput(claimType, claimStatus, preference, facts.lines(), facts.applications(),
                facts.adjustments(), taxProfile);
    }

    /**
     * Everything the pricing of one order is a function of, read from its immutable rows: the lines as they were
     * sold, the merchant promotions the order received, where each of them landed, and - for the refund path - the
     * stored line each position came from together with the units it sold.
     */
    private OrderFacts orderFacts(TenantId tenant, UUID orderId) {
        List<PricedLine> pricedLines = jdbc.sql("""
                select i.id,
                       i.position,
                       i.quantity,
                       i.line_total_centavos,
                       i.merchant_discount_centavos,
                       i.tax_treatment,
                       i.statutory_discount_eligible,
                       i.source,
                       i.bundle_instance_id
                  from order_items i
                 where i.restaurant_id = :tenant and i.order_id = :orderId
                 order by i.position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((row, number) -> new PricedLine(row.getObject("id", UUID.class),
                        row.getInt("quantity"),
                        new SelectionInput.SelectionLine(row.getInt("position"),
                                row.getLong("line_total_centavos"), row.getLong("merchant_discount_centavos"),
                                TaxTreatment.valueOf(row.getString("tax_treatment")),
                                row.getBoolean("statutory_discount_eligible"),
                                REWARD_SOURCE.equals(row.getString("source")),
                                row.getObject("bundle_instance_id", UUID.class) != null)))
                .list();
        if (pricedLines.isEmpty()) {
            throw new IllegalStateException("Discount claim order has no item snapshots");
        }
        List<SelectionInput.SelectionLine> lines = new ArrayList<>(pricedLines.size());
        Map<Integer, UUID> orderItemIdByPosition = new LinkedHashMap<>();
        Map<Integer, Integer> quantityByPosition = new LinkedHashMap<>();
        for (PricedLine pricedLine : pricedLines) {
            lines.add(pricedLine.line());
            orderItemIdByPosition.put(pricedLine.line().position(), pricedLine.id());
            quantityByPosition.put(pricedLine.line().position(), pricedLine.quantity());
        }
        List<Footprint> footprints = jdbc.sql("""
                select a.id              as application_id,
                       a.promotion_type  as promotion_type,
                       a.discount_centavos as application_discount_centavos,
                       i.position        as line_position,
                       sum(d.discount_centavos) as discount_centavos
                  from order_promotion_adjustments d
                  join order_promotion_applications a
                    on a.restaurant_id = d.restaurant_id and a.order_id = d.order_id and a.id = d.application_id
                  join order_items i
                    on i.restaurant_id = d.restaurant_id and i.order_id = d.order_id and i.id = d.order_item_id
                 where d.restaurant_id = :tenant and d.order_id = :orderId
                 group by a.id, a.promotion_type, a.discount_centavos, i.position
                 order by a.id, i.position
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((row, number) -> new Footprint(row.getObject("application_id", UUID.class),
                        PromotionType.valueOf(row.getString("promotion_type")),
                        row.getLong("application_discount_centavos"), row.getInt("line_position"),
                        row.getLong("discount_centavos")))
                .list();
        Map<UUID, SelectionInput.SelectionApplication> applications = new LinkedHashMap<>();
        List<SelectionInput.SelectionAdjustment> adjustments = new ArrayList<>(footprints.size());
        for (Footprint footprint : footprints) {
            applications.computeIfAbsent(footprint.applicationId(),
                    id -> new SelectionInput.SelectionApplication(id, footprint.promotionType(),
                            footprint.applicationDiscountCentavos()));
            adjustments.add(new SelectionInput.SelectionAdjustment(footprint.applicationId(),
                    footprint.linePosition(), footprint.discountCentavos()));
        }
        return new OrderFacts(
                new SelectionFacts(lines, List.copyOf(applications.values()), adjustments),
                new OrderFacts.PricedLineKeys(orderItemIdByPosition, quantityByPosition));
    }

    /**
     * The merchant promotion policy the order's current snapshot was priced under. Reading it here, rather than
     * from the constant again, keeps a policy bump between a diner's checkout and a decision from retroactively
     * relabelling which promotion rules priced the order.
     */
    private String storedPromotionPolicyVersion(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select cs.promotion_policy_version
                  from orders o
                  join calculation_snapshots cs
                    on cs.restaurant_id = o.restaurant_id and cs.id = o.current_calculation_snapshot_id
                 where o.restaurant_id = :tenant and o.id = :orderId
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    private static StatutoryCalculationInput input(StatutoryClaimType type, PricedOrder priced,
            MerchantAdjustment merchant, TaxProfile taxProfile) {
        List<StatutoryCalculationInput.Line> lines = new ArrayList<>(priced.lines().size());
        for (int position = 0; position < priced.lines().size(); position++) {
            PricedOrder.PricedLine line = priced.lines().get(position);
            long net = Math.subtractExact(line.lineTotalCentavos(), merchant.lineDiscountCentavos(position));
            lines.add(new StatutoryCalculationInput.Line(net, line.taxTreatment(),
                    line.statutoryDiscountEligible()));
        }
        return new StatutoryCalculationInput(type, lines, taxProfile);
    }

    /** An absent preference is {@code BEST}: a claimant who said nothing asked for the better of the two. */
    private static DiscountPreference preferenceOf(ClaimEvidence evidence) {
        return evidence.preference() == null ? DiscountPreference.BEST : evidence.preference();
    }

    /**
     * Decides what the claim's consent row says, which is the one place the restaurant's consent cutoff is read.
     * Both creation paths come through here, so the gate cannot hold on one and not the other.
     *
     * <p>Before the cutoff an absent or unacknowledged consent block is accepted and recorded as pre-program, with
     * a warning, because the three claim request bodies refuse unknown fields and so neither deploy order avoids a
     * broken window — and a refusal in the middle of a senior citizen's checkout is the one failure this program
     * must not cause. After it, the same request is {@code 400 consent-required}.
     *
     * @throws ApiProblemException 400 {@code consent-required} once the restaurant's cutoff has passed
     */
    private ClaimEvidenceCustody.Consent resolveConsent(TenantId tenant, ClaimConsent submitted, Instant now) {
        if (submitted != null && submitted.acknowledged()) {
            return new ClaimEvidenceCustody.Consent(submitted.noticeVersion(), submitted.channel(),
                    submitted.recordedBy());
        }
        Instant requiredFrom = policies.consentRequiredFrom(tenant).orElse(now);
        if (!now.isBefore(requiredFrom)) {
            LOG.info("Statutory claim refused: the privacy notice was not acknowledged");
            throw new ApiProblemException(HttpStatus.BAD_REQUEST,
                    "Please confirm you have read the privacy notice.", CONSENT_REQUIRED);
        }
        LOG.warn("A statutory claim was accepted with no consent record, before this restaurant's cutoff "
                + "restaurantId={} consentRequiredFrom={}", tenant.value(), requiredFrom);
        return new ClaimEvidenceCustody.Consent(NO_NOTICE_DISPLAYED, ClaimConsentChannel.LEGACY_PRE_CONSENT, null);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }

    /** What one application took off one line, with the application's own type and total. */
    private record Footprint(UUID applicationId, PromotionType promotionType, long applicationDiscountCentavos,
            int linePosition, long discountCentavos) {
    }

    /** One stored line, as the pricing needs it and as a refund addresses it. */
    private record PricedLine(UUID id, int quantity, SelectionInput.SelectionLine line) {
    }

    /** The order a refund is priced against: its number for the log, and the snapshot it was charged under. */
    private record RefundedOrder(String orderNumber, UUID chargedSnapshotId) {
    }

    /**
     * The claimant's own submission. The preference travels with the claim it belongs to, so it is stated once
     * here rather than as a separate argument to {@code createPending}.
     *
     * <p>{@code consent} is a <strong>required component</strong>, which is the whole point of it: there are two
     * creation paths today and any number later, and a rule enforced in each is a rule the next one misses. A
     * required component makes a missed one a compile error. Its <em>value</em> may be null, which represents a
     * request that carried no consent block at all — the one state the cutoff exists to decide about — and there
     * is deliberately no compatibility constructor that omits it.
     *
     * @param preference what the claimant asked the selection to do; absent means {@code BEST}
     */
    public record ClaimEvidence(StatutoryClaimType type, DiscountPreference preference, String customerName,
            String idType, String idReference, ClaimConsent consent) {
    }

    /**
     * The acknowledgement a claim arrived with. The channel and the recording staff member are decided by the
     * server from the order, never named by the request: that is what makes a counter attestation tellable from a
     * diner's own tick, because a browser cannot claim to be a counter.
     *
     * @param noticeVersion the version the claimant was actually shown, stored as sent
     * @param acknowledged false is the same refusal as an absent consent block
     * @param recordedBy the cashier who took the attestation, and null for a diner's own tick
     */
    public record ClaimConsent(String noticeVersion, boolean acknowledged, ClaimConsentChannel channel,
            UUID recordedBy) {
    }

    public record PendingClaim(UUID claimId, UUID snapshotId, long version, StatutoryClaimStatus status,
            StatutoryCalculation calculation, RecordedDiscountSelection selection) {
    }

    public record CurrentCalculation(UUID snapshotId, StatutoryClaimStatus claimStatus, boolean provisional,
            StatutoryCalculation calculation, RecordedDiscountSelection selection) {
    }

    /** The new snapshot, and the refund that the move from the previous one to it represents. */
    public record RefundRemainder(UUID snapshotId, long amountCentavos, long grossCentavos,
            long merchantDiscountCentavos, long vatExemptCentavos, long statutoryDiscountCentavos) {
    }

    /**
     * @param customerName the claimant's name, and null once the evidence has been purged
     * @param evidenceState what the reader may see of the evidence, as a named state rather than something a
     *        client infers from a null name
     */
    public record ClaimView(UUID claimId, UUID orderId, StatutoryClaimType type, StatutoryClaimStatus status,
            long version, String customerName, String idType, String idReferenceMasked, Instant submittedAt,
            Instant decidedAt, UUID decidedBy, String rejectionReason, UUID snapshotId, boolean provisional,
            StatutoryCalculation calculation, RecordedDiscountSelection selection,
            ClaimEvidenceState evidenceState, Instant evidencePurgedAt) {
    }
}
