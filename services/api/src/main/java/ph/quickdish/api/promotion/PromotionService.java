package ph.quickdish.api.promotion;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.catalog.CatalogService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableService;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.PermitRequirement;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionDefinition.QualifierScope;
import ph.quickdish.api.promotion.PromotionDefinition.StackingPolicy;
import ph.quickdish.api.promotion.PromotionDefinition.TargetPurpose;
import ph.quickdish.api.promotion.PromotionDefinition.TargetType;
import ph.quickdish.api.promotion.PromotionRequests.CreatePromotionRequest;
import ph.quickdish.api.promotion.PromotionRequests.DraftRequest;
import ph.quickdish.api.promotion.PromotionRequests.PromotionBundleGroupRequest;
import ph.quickdish.api.promotion.PromotionRequests.PromotionBundleTargetRequest;
import ph.quickdish.api.promotion.PromotionRequests.PromotionComplianceRequest;
import ph.quickdish.api.promotion.PromotionRequests.PromotionRewardRequest;
import ph.quickdish.api.promotion.PromotionRequests.PromotionScheduleRequest;
import ph.quickdish.api.promotion.PromotionRequests.PromotionTargetRequest;
import ph.quickdish.api.promotion.PromotionRequests.PromotionUsageLimitsRequest;
import ph.quickdish.api.promotion.PromotionRequests.UpdatePromotionRequest;
import ph.quickdish.api.promotion.PromotionReservationService.PromotionUsage;
import ph.quickdish.api.promotion.PromotionViews.PromotionBundleGroupView;
import ph.quickdish.api.promotion.PromotionViews.PromotionBundleTargetView;
import ph.quickdish.api.promotion.PromotionViews.PromotionComplianceView;
import ph.quickdish.api.promotion.PromotionViews.PromotionPage;
import ph.quickdish.api.promotion.PromotionViews.PromotionRewardView;
import ph.quickdish.api.promotion.PromotionViews.PromotionScheduleView;
import ph.quickdish.api.promotion.PromotionViews.PromotionStatus;
import ph.quickdish.api.promotion.PromotionViews.PromotionTargetView;
import ph.quickdish.api.promotion.PromotionViews.PromotionUsageLimitsView;
import ph.quickdish.api.promotion.PromotionViews.PromotionUsageView;
import ph.quickdish.api.promotion.PromotionViews.PromotionView;

/** ADMIN-only promotion draft, publication, and lifecycle use cases. */
@Service
public class PromotionService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final long MAX_CENTAVOS = 100_000_000L;
    private static final String CODE_UNIQUE_CONSTRAINT = "promotion_codes_active_restaurant_code_key";

    private final JdbcClient jdbc;
    private final CatalogService catalog;
    private final TableService tables;
    private final PromotionReservationService reservations;
    private final AuditTrail audit;
    private final Clock clock;

    PromotionService(JdbcClient jdbc, CatalogService catalog, TableService tables,
            PromotionReservationService reservations, AuditTrail audit, Clock clock) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.tables = tables;
        this.reservations = reservations;
        this.audit = audit;
        this.clock = clock;
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_READ')")
    @Transactional(readOnly = true)
    public PromotionPage list(PromotionStatus status, PromotionType type, ActivationMode activation,
            int page, int size) {
        UUID tenant = CurrentStaff.current().restaurantId().value();
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw invalid("page must be 0 or more and size between 1 and 100.");
        }
        List<PromotionView> matching = jdbc.sql("""
                select id from promotions
                 where restaurant_id = :tenant
                """)
                .param("tenant", tenant)
                .query(UUID.class)
                .list().stream()
                .map(id -> view(tenant, id))
                .filter(item -> status == null || item.status() == status)
                .filter(item -> type == null || item.type() == type)
                .filter(item -> activation == null || item.activation() == activation)
                .sorted(defaultOrder())
                .toList();
        int from = Math.min(page * size, matching.size());
        int to = Math.min(from + size, matching.size());
        int totalPages = matching.isEmpty() ? 0 : (matching.size() + size - 1) / size;
        return new PromotionPage(List.copyOf(matching.subList(from, to)), page, size, matching.size(), totalPages);
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_READ')")
    @Transactional(readOnly = true)
    public PromotionView get(UUID promotionId) {
        return view(CurrentStaff.current().restaurantId().value(), promotionId);
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @Transactional
    public PromotionView create(CreatePromotionRequest request) {
        UUID tenant = CurrentStaff.current().restaurantId().value();
        Draft draft = validate(request);
        validateTargets(draft);
        UUID promotionId = UUID.randomUUID();
        Instant now = clock.instant();
        jdbc.sql("""
                insert into promotions
                  (id, restaurant_id, name, lifecycle, created_at, updated_at)
                values (:id, :tenant, :name, 'DRAFT', :now, :now)
                """)
                .param("id", promotionId)
                .param("tenant", tenant)
                .param("name", draft.name())
                .param("now", databaseTime(now))
                .update();
        insertRevision(tenant, promotionId, 1, draft, now);
        jdbc.sql("""
                update promotions set current_revision_number = 1
                 where restaurant_id = :tenant and id = :id
                """)
                .param("tenant", tenant)
                .param("id", promotionId)
                .update();
        audit.record(AuditEvent.PROMOTION_CREATED, promotionId, draft.name(),
                AuditDetails.of(AuditEvent.PROMOTION_CREATED).text("promotionType", draft.type().name()).build());
        return view(tenant, promotionId);
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @Transactional
    public PromotionView update(UUID promotionId, UpdatePromotionRequest request) {
        UUID tenant = CurrentStaff.current().restaurantId().value();
        Draft draft = validate(request);
        validateTargets(draft);
        MutationState state = lock(tenant, promotionId);
        requireVersion(state, request.expectedVersion());
        if (state.lifecycle().equals("ARCHIVED")) {
            throw conflict("Archived promotions cannot be edited.");
        }
        Instant now = clock.instant();
        boolean currentPublished = isPublished(tenant, promotionId, state.currentRevision());
        int revision = currentPublished ? state.currentRevision() + 1 : state.currentRevision();
        if (currentPublished) {
            insertRevision(tenant, promotionId, revision, draft, now);
        } else {
            deleteDraftChildren(tenant, promotionId, revision);
            updateRevision(tenant, promotionId, revision, draft, now);
            insertChildren(tenant, promotionId, revision, draft, now);
        }
        int changed = jdbc.sql("""
                update promotions
                   set name = :name, current_revision_number = :revision,
                       version = version + 1, updated_at = :now
                 where restaurant_id = :tenant and id = :id and version = :version
                """)
                .param("name", draft.name())
                .param("revision", revision)
                .param("now", databaseTime(now))
                .param("tenant", tenant)
                .param("id", promotionId)
                .param("version", state.version())
                .update();
        if (changed != 1) {
            throw stale();
        }
        // The revision number, not the fields: a promotion's terms live in a revision row, and naming the number
        // is what lets an auditor read the exact terms this edit produced rather than a list of column names.
        audit.record(AuditEvent.PROMOTION_UPDATED, promotionId, draft.name(),
                AuditDetails.of(AuditEvent.PROMOTION_UPDATED)
                        .names("changedFields", List.of("revision" + revision))
                        .build());
        return view(tenant, promotionId);
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @Transactional
    public PromotionView publish(UUID promotionId, long expectedVersion) {
        UUID tenant = CurrentStaff.current().restaurantId().value();
        MutationState state = lock(tenant, promotionId);
        requireVersion(state, expectedVersion);
        if (state.lifecycle().equals("ARCHIVED")) {
            throw conflict("Archived promotions cannot be published.");
        }
        if (isPublished(tenant, promotionId, state.currentRevision())) {
            throw conflict("The promotion has no draft changes to publish.");
        }
        requireRemainingLimit(tenant, promotionId, state.currentRevision());
        Instant now = clock.instant();
        try {
            jdbc.sql("""
                    update promotion_revisions set published_at = :now, updated_at = :now
                     where restaurant_id = :tenant and promotion_id = :id and revision_number = :revision
                    """)
                    .param("now", databaseTime(now))
                    .param("tenant", tenant)
                    .param("id", promotionId)
                    .param("revision", state.currentRevision())
                    .update();
            deactivateCodes(tenant, promotionId, now);
            activateCode(tenant, promotionId, state.currentRevision(), now);
            updateLifecycle(tenant, promotionId, state.version(), "PUBLISHED", state.currentRevision(), now);
        } catch (DataIntegrityViolationException exception) {
            throw translateIntegrity(exception);
        }
        audit.record(AuditEvent.PROMOTION_PUBLISHED, promotionId, null, AuditDetails.NONE);
        return view(tenant, promotionId);
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @Transactional
    public PromotionView pause(UUID promotionId, long expectedVersion) {
        UUID tenant = CurrentStaff.current().restaurantId().value();
        MutationState state = lock(tenant, promotionId);
        requireVersion(state, expectedVersion);
        if (!state.lifecycle().equals("PUBLISHED")) {
            throw conflict("Only a published promotion can be paused.");
        }
        Instant now = clock.instant();
        deactivateCodes(tenant, promotionId, now);
        updateLifecycle(tenant, promotionId, state.version(), "PAUSED", state.publishedRevision(), now);
        audit.record(AuditEvent.PROMOTION_PAUSED, promotionId, null, AuditDetails.NONE);
        return view(tenant, promotionId);
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @Transactional
    public PromotionView resume(UUID promotionId, long expectedVersion) {
        UUID tenant = CurrentStaff.current().restaurantId().value();
        MutationState state = lock(tenant, promotionId);
        requireVersion(state, expectedVersion);
        if (!state.lifecycle().equals("PAUSED") || state.publishedRevision() == null) {
            throw conflict("Only a paused promotion can be resumed.");
        }
        requireRemainingLimit(tenant, promotionId, state.publishedRevision());
        Instant now = clock.instant();
        try {
            activateCode(tenant, promotionId, state.publishedRevision(), now);
            updateLifecycle(tenant, promotionId, state.version(), "PUBLISHED", state.publishedRevision(), now);
        } catch (DataIntegrityViolationException exception) {
            throw translateIntegrity(exception);
        }
        audit.record(AuditEvent.PROMOTION_RESUMED, promotionId, null, AuditDetails.NONE);
        return view(tenant, promotionId);
    }

    @PreAuthorize("hasAuthority('PERM_PROMOTION_WRITE')")
    @Transactional
    public PromotionView archive(UUID promotionId, long expectedVersion) {
        UUID tenant = CurrentStaff.current().restaurantId().value();
        MutationState state = lock(tenant, promotionId);
        requireVersion(state, expectedVersion);
        if (state.lifecycle().equals("ARCHIVED")) {
            throw conflict("The promotion is already archived.");
        }
        Instant now = clock.instant();
        deactivateCodes(tenant, promotionId, now);
        updateLifecycle(tenant, promotionId, state.version(), "ARCHIVED", state.publishedRevision(), now);
        audit.record(AuditEvent.PROMOTION_ARCHIVED, promotionId, null, AuditDetails.NONE);
        return view(tenant, promotionId);
    }

    private Draft validate(DraftRequest request) {
        String name = request.name().strip();
        if (name.isEmpty() || name.length() > 120 || hasControl(name)) {
            throw invalid("name must be 1-120 characters without control characters.");
        }
        if (!request.startsAt().isBefore(request.endsAt())) {
            throw invalid("endsAt must be after startsAt.");
        }
        requireCentavos("minimumSpendCentavos", request.minimumSpendCentavos());
        PromotionRewardRequest reward = request.reward();
        validateReward(request.type(), reward);
        if (request.type() == PromotionType.BUNDLE && request.minimumSpendCentavos() != 0) {
            // A bundle's own price is its condition. A minimum spend would quietly charge the normal price for a
            // bundle a diner picked, so it is refused rather than honoured.
            throw invalid("A bundle cannot have a minimum spend. Its price is what the guest pays for it.");
        }
        if (reward.fixedDiscountCentavos() != null) {
            requireCentavos("fixedDiscountCentavos", reward.fixedDiscountCentavos());
        }
        if (reward.maximumDiscountCentavos() != null) {
            requireCentavos("maximumDiscountCentavos", reward.maximumDiscountCentavos());
        }
        String code = normalizeCode(request.code());
        if ((request.activation() == ActivationMode.PROMO_CODE) != (code != null)) {
            throw invalid("Promo-code activation requires one code; automatic promotions cannot have a code.");
        }
        for (PromotionScheduleRequest schedule : request.schedules()) {
            if (!schedule.startsAt().isBefore(schedule.endsAt())) {
                throw invalid("Recurring schedules must start before they end on the same day.");
            }
        }
        PromotionUsageLimitsRequest limits = request.usageLimits();
        if (limits.maximumRedemptions() != null && limits.maximumRedemptions() < 1) {
            throw invalid("maximumRedemptions must be positive.");
        }
        if (limits.maximumBudgetCentavos() != null) {
            requireCentavos("maximumBudgetCentavos", limits.maximumBudgetCentavos());
        }
        PromotionComplianceRequest compliance = request.compliance();
        if (compliance.validFrom() != null && compliance.validUntil() != null
                && compliance.validFrom().isAfter(compliance.validUntil())) {
            throw invalid("Compliance validUntil must not precede validFrom.");
        }
        Set<String> targetKeys = new HashSet<>();
        for (PromotionTargetRequest target : request.targets()) {
            if (!targetKeys.add(target.purpose() + ":" + target.type() + ":" + target.targetId())) {
                throw invalid("Promotion targets must not contain duplicates.");
            }
        }
        Set<String> scheduleKeys = new HashSet<>();
        for (PromotionScheduleRequest schedule : request.schedules()) {
            if (!scheduleKeys.add(schedule.dayOfWeek() + ":" + schedule.startsAt() + ":" + schedule.endsAt())) {
                throw invalid("Promotion schedules must not contain duplicates.");
            }
        }
        return new Draft(name, request.type(), request.activation(), code, request.stacking(), request.priority(),
                request.startsAt(), request.endsAt(), request.minimumSpendCentavos(), reward,
                request.includeAddOns(), List.copyOf(request.targets()), List.copyOf(request.schedules()), limits,
                new PromotionComplianceRequest(compliance.permitRequirement(), clean(compliance.agency()),
                        clean(compliance.permitNumber()), compliance.validFrom(), compliance.validUntil()));
    }

    /**
     * Each reward shape carries exactly its own fields, so a campaign can never be stored with two rewards or
     * with half of one. A Buy X Get Y that qualifies on its own reward product must name that product.
     */
    private static void validateReward(PromotionType type, PromotionRewardRequest reward) {
        switch (type) {
            case PERCENTAGE -> {
                if (reward.percentageBasisPoints() == null || reward.percentageBasisPoints() < 1
                        || reward.percentageBasisPoints() > 10_000 || reward.fixedDiscountCentavos() != null) {
                    throw invalid("A percentage promotion requires percentageBasisPoints from 1 to 10000 only.");
                }
                requireNoItemReward(reward);
                requireNoBundle(reward);
            }
            case FIXED_AMOUNT -> {
                if (reward.fixedDiscountCentavos() == null || reward.percentageBasisPoints() != null
                        || reward.maximumDiscountCentavos() != null) {
                    throw invalid("A fixed promotion requires fixedDiscountCentavos only.");
                }
                requireNoItemReward(reward);
                requireNoBundle(reward);
            }
            case BUNDLE -> {
                requireNoAmountReward(reward);
                requireNoItemReward(reward);
                validateBundle(reward);
            }
            case BUY_X_GET_Y -> {
                requireNoAmountReward(reward);
                requireNoBundle(reward);
                if (reward.buyQuantity() == null || reward.buyQuantity() < 1 || reward.buyQuantity() > 99
                        || reward.rewardQuantity() == null || reward.rewardQuantity() < 1
                        || reward.rewardQuantity() > 99 || reward.qualifierScope() == null
                        || reward.rewardDiscountBasisPoints() == null
                        || reward.rewardDiscountBasisPoints() < 1
                        || reward.rewardDiscountBasisPoints() > 10_000) {
                    throw invalid("A Buy X Get Y promotion requires buyQuantity, rewardQuantity, qualifierScope, "
                            + "and rewardDiscountBasisPoints from 1 to 10000.");
                }
                if (reward.qualifierScope() == QualifierScope.REWARD_PRODUCT && reward.rewardProductId() == null) {
                    throw invalid("Qualifying by the reward item requires a reward item.");
                }
            }
            case FREE_ITEM -> {
                requireNoAmountReward(reward);
                requireNoBundle(reward);
                if (reward.rewardProductId() == null || reward.rewardQuantity() == null
                        || reward.rewardQuantity() < 1 || reward.rewardQuantity() > 99
                        || reward.buyQuantity() != null || reward.qualifierScope() != null
                        || reward.rewardDiscountBasisPoints() != null) {
                    throw invalid("A free item promotion requires rewardProductId and rewardQuantity only.");
                }
            }
        }
    }

    private static void requireNoItemReward(PromotionRewardRequest reward) {
        if (reward.buyQuantity() != null || reward.qualifierScope() != null || reward.rewardQuantity() != null
                || reward.rewardProductId() != null || reward.rewardDiscountBasisPoints() != null) {
            throw invalid("An amount promotion must not carry item reward fields.");
        }
    }

    private static void requireNoAmountReward(PromotionRewardRequest reward) {
        if (reward.percentageBasisPoints() != null || reward.fixedDiscountCentavos() != null
                || reward.maximumDiscountCentavos() != null) {
            throw invalid("An item reward promotion must not carry a percentage or fixed amount.");
        }
    }

    private static void requireNoBundle(PromotionRewardRequest reward) {
        if (reward.bundlePriceCentavos() != null || !reward.groups().isEmpty()) {
            throw invalid("Only a bundle promotion carries a bundle price and bundle choices.");
        }
    }

    /**
     * A bundle names one price and the choices a diner fills. Each group needs a name, how many units of it the
     * bundle includes, and at least one product or category the diner may choose from.
     */
    private static void validateBundle(PromotionRewardRequest reward) {
        if (reward.rewardProductId() != null || reward.buyQuantity() != null || reward.rewardQuantity() != null
                || reward.qualifierScope() != null || reward.rewardDiscountBasisPoints() != null) {
            throw invalid("A bundle promotion must not carry item reward fields.");
        }
        if (reward.bundlePriceCentavos() == null) {
            throw invalid("A bundle promotion requires bundlePriceCentavos.");
        }
        requireCentavos("bundlePriceCentavos", reward.bundlePriceCentavos());
        List<PromotionBundleGroupRequest> groups = reward.groups();
        if (groups.isEmpty() || groups.size() > PromotionDefinition.MAX_BUNDLE_GROUPS) {
            throw invalid("A bundle needs 1 to %d choices.".formatted(PromotionDefinition.MAX_BUNDLE_GROUPS));
        }
        for (PromotionBundleGroupRequest group : groups) {
            String name = group.name() == null ? "" : group.name().strip();
            if (name.isEmpty() || name.length() > 80 || hasControl(name)) {
                throw invalid("Every bundle choice needs a name of 1-80 characters without control characters.");
            }
            if (group.requiredQuantity() == null || group.requiredQuantity() < 1
                    || group.requiredQuantity() > PromotionDefinition.MAX_LINE_QUANTITY) {
                throw invalid("“%s” must include a whole number of 1 to 99 items.".formatted(name));
            }
            if (group.targets() == null || group.targets().isEmpty()) {
                throw invalid("“%s” needs at least one item or category guests can choose from.".formatted(name));
            }
            Set<String> seen = new HashSet<>();
            for (PromotionBundleTargetRequest target : group.targets()) {
                if (target.type() == TargetType.TABLE) {
                    throw invalid("A bundle choice offers items and categories only.");
                }
                if (!seen.add(target.type() + ":" + target.targetId())) {
                    throw invalid("“%s” must not list the same item or category twice.".formatted(name));
                }
            }
        }
    }

    private void validateTargets(Draft draft) {
        List<UUID> productIds = new java.util.ArrayList<>(targetIds(draft, TargetType.PRODUCT));
        List<UUID> categoryIds = new java.util.ArrayList<>(targetIds(draft, TargetType.CATEGORY));
        for (PromotionBundleGroupRequest group : draft.reward().groups()) {
            productIds.addAll(bundleTargetIds(group, TargetType.PRODUCT));
            categoryIds.addAll(bundleTargetIds(group, TargetType.CATEGORY));
        }
        List<UUID> tableIds = targetIds(draft, TargetType.TABLE);
        catalog.requirePromotionTargets(productIds.stream().distinct().toList(),
                categoryIds.stream().distinct().toList());
        tables.requirePromotionTargets(tableIds);
        if (draft.reward().rewardProductId() != null) {
            catalog.requirePromotionRewardProduct(draft.reward().rewardProductId());
        }
        validateBundlePrice(draft);
    }

    /**
     * A bundle must be a deal. Its price is compared with the least the same items could ever cost at normal
     * prices: the cheapest allowed product of every group, times the units the group includes. A price at or
     * above that total would charge some guests more for the bundle than for the items themselves, and a group
     * that can no longer be filled makes the bundle impossible to sell at all.
     */
    private void validateBundlePrice(Draft draft) {
        List<PromotionBundleGroupRequest> groups = draft.reward().groups();
        if (groups.isEmpty()) {
            return;
        }
        long minimumNormalTotal = 0;
        for (PromotionBundleGroupRequest group : groups) {
            List<Long> prices = catalog.promotionBundleGroupPrices(bundleTargetIds(group, TargetType.PRODUCT),
                    bundleTargetIds(group, TargetType.CATEGORY));
            long cheapest = prices.stream().mapToLong(Long::longValue).min().orElseThrow(() -> invalid(
                    "“%s” has no menu items guests could choose. Add items to it, or remove the choice."
                            .formatted(group.name().strip())));
            minimumNormalTotal = Math.addExact(minimumNormalTotal,
                    Math.multiplyExact(cheapest, (long) group.requiredQuantity()));
        }
        if (draft.reward().bundlePriceCentavos() >= minimumNormalTotal) {
            throw invalid("The bundle price must be below %s, which is the least these items cost normally."
                    .formatted(pesos(minimumNormalTotal)));
        }
    }

    private static List<UUID> bundleTargetIds(PromotionBundleGroupRequest group, TargetType type) {
        return group.targets().stream().filter(target -> target.type() == type)
                .map(PromotionBundleTargetRequest::targetId).distinct().toList();
    }

    private static List<UUID> targetIds(Draft draft, TargetType type) {
        return draft.targets().stream().filter(target -> target.type() == type)
                .map(PromotionTargetRequest::targetId).distinct().toList();
    }

    private void insertRevision(UUID tenant, UUID promotionId, int revision, Draft draft, Instant now) {
        jdbc.sql("""
                insert into promotion_revisions
                  (id, restaurant_id, promotion_id, revision_number, name, promotion_type, activation_mode,
                   stacking_policy, priority, starts_at, ends_at, minimum_spend_centavos,
                   maximum_discount_centavos, percentage_basis_points, fixed_discount_centavos,
                   include_add_ons, maximum_redemptions, maximum_budget_centavos, permit_requirement,
                   permit_agency, permit_number, permit_valid_from, permit_valid_until,
                   buy_quantity, qualifier_scope, reward_quantity, reward_product_id,
                   reward_discount_basis_points, bundle_price_centavos, created_at, updated_at)
                values
                  (:rowId, :tenant, :promotionId, :revision, :name, :type, :activation,
                   :stacking, :priority, :startsAt, :endsAt, :minimumSpend,
                   :maximumDiscount, :basisPoints, :fixedDiscount,
                   :includeAddOns, :maximumRedemptions, :maximumBudget, :permitRequirement,
                   :permitAgency, :permitNumber, :permitValidFrom, :permitValidUntil,
                   :buyQuantity, :qualifierScope, :rewardQuantity, :rewardProductId,
                   :rewardBasisPoints, :bundlePrice, :now, :now)
                """)
                .param("rowId", UUID.randomUUID())
                .param("tenant", tenant)
                .param("promotionId", promotionId)
                .param("revision", revision)
                .params(revisionParams(draft, now))
                .update();
        insertChildren(tenant, promotionId, revision, draft, now);
    }

    private void updateRevision(UUID tenant, UUID promotionId, int revision, Draft draft, Instant now) {
        jdbc.sql("""
                update promotion_revisions
                   set name = :name, promotion_type = :type, activation_mode = :activation,
                       stacking_policy = :stacking, priority = :priority, starts_at = :startsAt,
                       ends_at = :endsAt, minimum_spend_centavos = :minimumSpend,
                       maximum_discount_centavos = :maximumDiscount,
                       percentage_basis_points = :basisPoints, fixed_discount_centavos = :fixedDiscount,
                       include_add_ons = :includeAddOns, maximum_redemptions = :maximumRedemptions,
                       maximum_budget_centavos = :maximumBudget, permit_requirement = :permitRequirement,
                       permit_agency = :permitAgency, permit_number = :permitNumber,
                       permit_valid_from = :permitValidFrom, permit_valid_until = :permitValidUntil,
                       buy_quantity = :buyQuantity, qualifier_scope = :qualifierScope,
                       reward_quantity = :rewardQuantity, reward_product_id = :rewardProductId,
                       reward_discount_basis_points = :rewardBasisPoints,
                       bundle_price_centavos = :bundlePrice,
                       updated_at = :now
                 where restaurant_id = :tenant and promotion_id = :promotionId and revision_number = :revision
                """)
                .param("tenant", tenant)
                .param("promotionId", promotionId)
                .param("revision", revision)
                .params(revisionParams(draft, now))
                .update();
    }

    private java.util.Map<String, Object> revisionParams(Draft draft, Instant now) {
        java.util.Map<String, Object> params = new java.util.HashMap<>();
        params.put("name", draft.name());
        params.put("type", draft.type().name());
        params.put("activation", draft.activation().name());
        params.put("stacking", draft.stacking().name());
        params.put("priority", draft.priority());
        params.put("startsAt", databaseTime(draft.startsAt()));
        params.put("endsAt", databaseTime(draft.endsAt()));
        params.put("minimumSpend", draft.minimumSpendCentavos());
        params.put("maximumDiscount", draft.reward().maximumDiscountCentavos());
        params.put("basisPoints", draft.reward().percentageBasisPoints());
        params.put("fixedDiscount", draft.reward().fixedDiscountCentavos());
        params.put("includeAddOns", draft.includeAddOns());
        params.put("maximumRedemptions", draft.usageLimits().maximumRedemptions());
        params.put("maximumBudget", draft.usageLimits().maximumBudgetCentavos());
        params.put("permitRequirement", draft.compliance().permitRequirement().name());
        params.put("permitAgency", draft.compliance().agency());
        params.put("permitNumber", draft.compliance().permitNumber());
        params.put("permitValidFrom", draft.compliance().validFrom());
        params.put("permitValidUntil", draft.compliance().validUntil());
        params.put("buyQuantity", draft.reward().buyQuantity());
        params.put("qualifierScope", draft.reward().qualifierScope() == null ? null
                : draft.reward().qualifierScope().name());
        params.put("rewardQuantity", draft.reward().rewardQuantity());
        params.put("rewardProductId", draft.reward().rewardProductId());
        params.put("rewardBasisPoints", draft.reward().rewardDiscountBasisPoints());
        params.put("bundlePrice", draft.reward().bundlePriceCentavos());
        params.put("now", databaseTime(now));
        return params;
    }

    private void insertChildren(UUID tenant, UUID promotionId, int revision, Draft draft, Instant now) {
        for (PromotionTargetRequest target : draft.targets()) {
            JdbcClient.StatementSpec statement = jdbc.sql("""
                    insert into promotion_targets
                      (id, restaurant_id, promotion_id, revision_number, purpose,
                       product_id, category_id, table_id, created_at)
                    values (:id, :tenant, :promotionId, :revision, :purpose,
                            :productId, :categoryId, :tableId, :now)
                    """)
                    .param("id", UUID.randomUUID())
                    .param("tenant", tenant)
                    .param("promotionId", promotionId)
                    .param("revision", revision)
                    .param("purpose", target.purpose().name())
                    .param("productId", target.type() == TargetType.PRODUCT ? target.targetId() : null)
                    .param("categoryId", target.type() == TargetType.CATEGORY ? target.targetId() : null)
                    .param("tableId", target.type() == TargetType.TABLE ? target.targetId() : null)
                    .param("now", databaseTime(now));
            statement.update();
        }
        for (PromotionScheduleRequest schedule : draft.schedules()) {
            jdbc.sql("""
                    insert into promotion_schedules
                      (id, restaurant_id, promotion_id, revision_number, day_of_week,
                       local_start_time, local_end_time, created_at)
                    values (:id, :tenant, :promotionId, :revision, :day, :startsAt, :endsAt, :now)
                    """)
                    .param("id", UUID.randomUUID())
                    .param("tenant", tenant)
                    .param("promotionId", promotionId)
                    .param("revision", revision)
                    .param("day", schedule.dayOfWeek().getValue())
                    .param("startsAt", schedule.startsAt())
                    .param("endsAt", schedule.endsAt())
                    .param("now", databaseTime(now))
                    .update();
        }
        int groupPosition = 0;
        for (PromotionBundleGroupRequest group : draft.reward().groups()) {
            UUID groupId = UUID.randomUUID();
            jdbc.sql("""
                    insert into promotion_bundle_groups
                      (id, restaurant_id, promotion_id, revision_number, position, name,
                       required_quantity, created_at)
                    values (:id, :tenant, :promotionId, :revision, :position, :name, :quantity, :now)
                    """)
                    .param("id", groupId)
                    .param("tenant", tenant)
                    .param("promotionId", promotionId)
                    .param("revision", revision)
                    .param("position", groupPosition++)
                    .param("name", group.name().strip())
                    .param("quantity", group.requiredQuantity())
                    .param("now", databaseTime(now))
                    .update();
            for (PromotionBundleTargetRequest target : group.targets()) {
                jdbc.sql("""
                        insert into promotion_bundle_group_targets
                          (id, restaurant_id, promotion_id, revision_number, group_id,
                           product_id, category_id, created_at)
                        values (:id, :tenant, :promotionId, :revision, :groupId,
                                :productId, :categoryId, :now)
                        """)
                        .param("id", UUID.randomUUID())
                        .param("tenant", tenant)
                        .param("promotionId", promotionId)
                        .param("revision", revision)
                        .param("groupId", groupId)
                        .param("productId", target.type() == TargetType.PRODUCT ? target.targetId() : null)
                        .param("categoryId", target.type() == TargetType.CATEGORY ? target.targetId() : null)
                        .param("now", databaseTime(now))
                        .update();
            }
        }
        if (draft.code() != null) {
            jdbc.sql("""
                    insert into promotion_codes
                      (id, restaurant_id, promotion_id, revision_number, normalized_code,
                       active, created_at, updated_at)
                    values (:id, :tenant, :promotionId, :revision, :code, false, :now, :now)
                    """)
                    .param("id", UUID.randomUUID())
                    .param("tenant", tenant)
                    .param("promotionId", promotionId)
                    .param("revision", revision)
                    .param("code", draft.code())
                    .param("now", databaseTime(now))
                    .update();
        }
    }

    private void deleteDraftChildren(UUID tenant, UUID promotionId, int revision) {
        // Bundle group targets point at their group, so they go first.
        for (String table : List.of("promotion_targets", "promotion_schedules", "promotion_codes",
                "promotion_bundle_group_targets", "promotion_bundle_groups")) {
            jdbc.sql("delete from " + table
                    + " where restaurant_id = :tenant and promotion_id = :id and revision_number = :revision")
                    .param("tenant", tenant)
                    .param("id", promotionId)
                    .param("revision", revision)
                    .update();
        }
    }

    private PromotionView view(UUID tenant, UUID promotionId) {
        PromotionRow row = jdbc.sql("""
                select p.id, p.name as campaign_name, p.lifecycle, p.current_revision_number,
                       p.published_revision_number, p.version, p.created_at, p.updated_at,
                       r.name, r.promotion_type, r.activation_mode, r.stacking_policy, r.priority,
                       r.starts_at, r.ends_at, r.minimum_spend_centavos, r.maximum_discount_centavos,
                       r.percentage_basis_points, r.fixed_discount_centavos, r.include_add_ons,
                       r.maximum_redemptions, r.maximum_budget_centavos, r.permit_requirement,
                       r.permit_agency, r.permit_number, r.permit_valid_from, r.permit_valid_until,
                       r.buy_quantity, r.qualifier_scope, r.reward_quantity, r.reward_product_id,
                       r.reward_discount_basis_points, r.bundle_price_centavos,
                       live.starts_at as live_starts_at, live.ends_at as live_ends_at,
                       live.maximum_redemptions as live_maximum_redemptions,
                       live.maximum_budget_centavos as live_maximum_budget_centavos
                  from promotions p
                  join promotion_revisions r
                    on r.restaurant_id = p.restaurant_id and r.promotion_id = p.id
                   and r.revision_number = p.current_revision_number
                  left join promotion_revisions live
                    on live.restaurant_id = p.restaurant_id and live.promotion_id = p.id
                   and live.revision_number = p.published_revision_number
                 where p.restaurant_id = :tenant and p.id = :id
                """)
                .param("tenant", tenant)
                .param("id", promotionId)
                .query(this::mapRow)
                .optional()
                .orElseThrow(PromotionService::notFound);
        List<PromotionTargetView> targets = targets(tenant, promotionId, row.currentRevision());
        List<PromotionScheduleView> schedules = schedules(tenant, promotionId, row.currentRevision());
        List<PromotionScheduleView> liveSchedules = row.publishedRevision() == null ? List.of()
                : schedules(tenant, promotionId, row.publishedRevision());
        String code = jdbc.sql("""
                select normalized_code from promotion_codes
                 where restaurant_id = :tenant and promotion_id = :id and revision_number = :revision
                """)
                .param("tenant", tenant)
                .param("id", promotionId)
                .param("revision", row.currentRevision())
                .query(String.class)
                .optional().orElse(null);
        PromotionUsage usage = reservations.usage(new TenantId(tenant), promotionId);
        return new PromotionView(row.id(), row.name(), row.lifecycle(), status(row, liveSchedules, usage),
                row.type(), row.activation(), code, row.stacking(), row.priority(), row.startsAt(), row.endsAt(),
                row.minimumSpendCentavos(), new PromotionRewardView(row.percentageBasisPoints(),
                        row.fixedDiscountCentavos(), row.maximumDiscountCentavos(), row.buyQuantity(),
                        row.qualifierScope(), row.rewardQuantity(), row.rewardProductId(),
                        row.rewardDiscountBasisPoints(), row.bundlePriceCentavos(),
                        bundleGroups(tenant, promotionId, row.currentRevision())),
                row.includeAddOns(), targets, schedules,
                new PromotionUsageLimitsView(row.maximumRedemptions(), row.maximumBudgetCentavos()),
                new PromotionUsageView(usage.redeemedRedemptions(), usage.redeemedDiscountCentavos(),
                        usage.reservedRedemptions(), usage.reservedDiscountCentavos()),
                new PromotionComplianceView(row.permitRequirement(),
                        row.permitAgency(), row.permitNumber(), row.permitValidFrom(), row.permitValidUntil()),
                row.currentRevision(), row.publishedRevision(), row.version(), row.createdAt(), row.updatedAt());
    }

    private PromotionRow mapRow(ResultSet row, int number) throws SQLException {
        return new PromotionRow(
                row.getObject("id", UUID.class), row.getString("name"), row.getString("lifecycle"),
                PromotionType.valueOf(row.getString("promotion_type")),
                ActivationMode.valueOf(row.getString("activation_mode")),
                StackingPolicy.valueOf(row.getString("stacking_policy")), row.getInt("priority"),
                row.getTimestamp("starts_at").toInstant(), row.getTimestamp("ends_at").toInstant(),
                row.getLong("minimum_spend_centavos"), nullableInteger(row, "percentage_basis_points"),
                nullableLong(row, "fixed_discount_centavos"), nullableLong(row, "maximum_discount_centavos"),
                row.getBoolean("include_add_ons"), nullableLong(row, "maximum_redemptions"),
                nullableLong(row, "maximum_budget_centavos"),
                PermitRequirement.valueOf(row.getString("permit_requirement")), row.getString("permit_agency"),
                row.getString("permit_number"), row.getObject("permit_valid_from", LocalDate.class),
                row.getObject("permit_valid_until", LocalDate.class),
                nullableInteger(row, "buy_quantity"), nullableQualifierScope(row),
                nullableInteger(row, "reward_quantity"), row.getObject("reward_product_id", UUID.class),
                nullableInteger(row, "reward_discount_basis_points"),
                nullableLong(row, "bundle_price_centavos"), row.getInt("current_revision_number"),
                nullableInteger(row, "published_revision_number"), row.getLong("version"),
                row.getTimestamp("created_at").toInstant(), row.getTimestamp("updated_at").toInstant(),
                nullableInstant(row, "live_starts_at"), nullableInstant(row, "live_ends_at"),
                nullableLong(row, "live_maximum_redemptions"),
                nullableLong(row, "live_maximum_budget_centavos"));
    }

    private List<PromotionTargetView> targets(UUID tenant, UUID promotionId, int revision) {
        return jdbc.sql("""
                select purpose, product_id, category_id, table_id
                  from promotion_targets
                 where restaurant_id = :tenant and promotion_id = :id and revision_number = :revision
                 order by created_at, id
                """)
                .param("tenant", tenant)
                .param("id", promotionId)
                .param("revision", revision)
                .query((row, number) -> {
                    UUID product = row.getObject("product_id", UUID.class);
                    UUID category = row.getObject("category_id", UUID.class);
                    UUID table = row.getObject("table_id", UUID.class);
                    TargetType type = product != null ? TargetType.PRODUCT
                            : category != null ? TargetType.CATEGORY : TargetType.TABLE;
                    UUID targetId = product != null ? product : category != null ? category : table;
                    return new PromotionTargetView(TargetPurpose.valueOf(row.getString("purpose")), type, targetId);
                }).list();
    }

    /** The bundle choices of one revision, in the order the merchant arranged them. */
    private List<PromotionBundleGroupView> bundleGroups(UUID tenant, UUID promotionId, int revision) {
        return jdbc.sql("""
                select g.id, g.position, g.name, g.required_quantity
                  from promotion_bundle_groups g
                 where g.restaurant_id = :tenant and g.promotion_id = :id and g.revision_number = :revision
                 order by g.position
                """)
                .param("tenant", tenant)
                .param("id", promotionId)
                .param("revision", revision)
                .query((row, number) -> new PromotionBundleGroupView(row.getInt("position"), row.getString("name"),
                        row.getInt("required_quantity"),
                        bundleGroupTargets(tenant, row.getObject("id", UUID.class))))
                .list();
    }

    private List<PromotionBundleTargetView> bundleGroupTargets(UUID tenant, UUID groupId) {
        return jdbc.sql("""
                select product_id, category_id from promotion_bundle_group_targets
                 where restaurant_id = :tenant and group_id = :groupId
                 order by created_at, id
                """)
                .param("tenant", tenant)
                .param("groupId", groupId)
                .query((row, number) -> {
                    UUID product = row.getObject("product_id", UUID.class);
                    return product != null
                            ? new PromotionBundleTargetView(TargetType.PRODUCT, product)
                            : new PromotionBundleTargetView(TargetType.CATEGORY,
                                    row.getObject("category_id", UUID.class));
                })
                .list();
    }

    private List<PromotionScheduleView> schedules(UUID tenant, UUID promotionId, int revision) {
        return jdbc.sql("""
                select day_of_week, local_start_time, local_end_time
                  from promotion_schedules
                 where restaurant_id = :tenant and promotion_id = :id and revision_number = :revision
                 order by day_of_week, local_start_time, local_end_time
                """)
                .param("tenant", tenant)
                .param("id", promotionId)
                .param("revision", revision)
                .query((row, number) -> new PromotionScheduleView(DayOfWeek.of(row.getInt("day_of_week")),
                        row.getObject("local_start_time", LocalTime.class),
                        row.getObject("local_end_time", LocalTime.class)))
                .list();
    }

    private PromotionStatus status(PromotionRow row, List<PromotionScheduleView> schedules, PromotionUsage usage) {
        if (row.lifecycle().equals("DRAFT") || row.publishedRevision() == null) {
            return PromotionStatus.DRAFT;
        }
        if (row.lifecycle().equals("ARCHIVED")) {
            return PromotionStatus.ENDED;
        }
        if (row.lifecycle().equals("PAUSED")) {
            return PromotionStatus.PAUSED;
        }
        // A campaign whose published limit has no room left is over for diners, whatever its dates say: it is
        // already invisible on the menu and in a quote.
        if (usage.exhausted(row.liveMaximumRedemptions(), row.liveMaximumBudgetCentavos())) {
            return PromotionStatus.LIMIT_REACHED;
        }
        Instant now = clock.instant();
        if (now.isBefore(row.liveStartsAt())) {
            return PromotionStatus.SCHEDULED;
        }
        if (!now.isBefore(row.liveEndsAt())) {
            return PromotionStatus.ENDED;
        }
        if (schedules.isEmpty()) {
            return PromotionStatus.ACTIVE;
        }
        ZonedDateTime local = now.atZone(PromotionDefinition.MANILA);
        boolean active = schedules.stream().anyMatch(schedule -> schedule.dayOfWeek() == local.getDayOfWeek()
                && !local.toLocalTime().isBefore(schedule.startsAt())
                && local.toLocalTime().isBefore(schedule.endsAt()));
        return active ? PromotionStatus.ACTIVE : PromotionStatus.SCHEDULED;
    }

    private static Comparator<PromotionView> defaultOrder() {
        return Comparator.comparingInt((PromotionView item) ->
                        item.status() == PromotionStatus.ACTIVE || item.status() == PromotionStatus.SCHEDULED ? 0 : 1)
                .thenComparing(PromotionView::startsAt)
                .thenComparing(PromotionView::name)
                .thenComparing(PromotionView::id);
    }

    private MutationState lock(UUID tenant, UUID promotionId) {
        return jdbc.sql("""
                select lifecycle, current_revision_number, published_revision_number, version
                  from promotions
                 where restaurant_id = :tenant and id = :id
                 for update
                """)
                .param("tenant", tenant)
                .param("id", promotionId)
                .query((row, number) -> new MutationState(row.getString("lifecycle"),
                        row.getInt("current_revision_number"), nullableInteger(row, "published_revision_number"),
                        row.getLong("version")))
                .optional().orElseThrow(PromotionService::notFound);
    }

    /**
     * Refuses to put a revision in front of diners when the limit it carries is already used up. Publishing or
     * resuming it would advertise a campaign no checkout could apply, so the merchant is told to raise the limit
     * first.
     */
    private void requireRemainingLimit(UUID tenant, UUID promotionId, int revision) {
        Limits limits = jdbc.sql("""
                select maximum_redemptions, maximum_budget_centavos
                  from promotion_revisions
                 where restaurant_id = :tenant and promotion_id = :id and revision_number = :revision
                """)
                .param("tenant", tenant)
                .param("id", promotionId)
                .param("revision", revision)
                .query((row, number) -> new Limits(nullableLong(row, "maximum_redemptions"),
                        nullableLong(row, "maximum_budget_centavos")))
                .optional()
                .orElseThrow(PromotionService::notFound);
        if (limits.maximumRedemptions() == null && limits.maximumBudgetCentavos() == null) {
            return;
        }
        PromotionUsage usage = reservations.usage(new TenantId(tenant), promotionId);
        if (usage.exhausted(limits.maximumRedemptions(), limits.maximumBudgetCentavos())) {
            throw conflict("This promotion has already reached its usage limit. Raise the limit, then try again.");
        }
    }

    private boolean isPublished(UUID tenant, UUID promotionId, int revision) {
        return Boolean.TRUE.equals(jdbc.sql("""
                select published_at is not null from promotion_revisions
                 where restaurant_id = :tenant and promotion_id = :id and revision_number = :revision
                """)
                .param("tenant", tenant)
                .param("id", promotionId)
                .param("revision", revision)
                .query(Boolean.class).single());
    }

    private void updateLifecycle(UUID tenant, UUID promotionId, long version, String lifecycle,
            Integer publishedRevision, Instant now) {
        int changed = jdbc.sql("""
                update promotions
                   set lifecycle = :lifecycle, published_revision_number = :publishedRevision,
                       version = version + 1, updated_at = :now
                 where restaurant_id = :tenant and id = :id and version = :version
                """)
                .param("lifecycle", lifecycle)
                .param("publishedRevision", publishedRevision)
                .param("now", databaseTime(now))
                .param("tenant", tenant)
                .param("id", promotionId)
                .param("version", version)
                .update();
        if (changed != 1) {
            throw stale();
        }
    }

    private void deactivateCodes(UUID tenant, UUID promotionId, Instant now) {
        jdbc.sql("""
                update promotion_codes set active = false, updated_at = :now
                 where restaurant_id = :tenant and promotion_id = :id and active
                """)
                .param("now", databaseTime(now))
                .param("tenant", tenant)
                .param("id", promotionId)
                .update();
    }

    private void activateCode(UUID tenant, UUID promotionId, int revision, Instant now) {
        jdbc.sql("""
                update promotion_codes set active = true, updated_at = :now
                 where restaurant_id = :tenant and promotion_id = :id and revision_number = :revision
                """)
                .param("now", databaseTime(now))
                .param("tenant", tenant)
                .param("id", promotionId)
                .param("revision", revision)
                .update();
    }

    private static void requireVersion(MutationState state, long expectedVersion) {
        if (state.version() != expectedVersion) {
            throw stale();
        }
    }

    private static ApiProblemException translateIntegrity(DataIntegrityViolationException exception) {
        if (String.valueOf(exception.getMostSpecificCause().getMessage()).contains(CODE_UNIQUE_CONSTRAINT)) {
            return conflict("Another active promotion already uses this code.");
        }
        throw exception;
    }

    private static String normalizeCode(String raw) {
        String code = clean(raw);
        if (code == null) {
            return null;
        }
        code = code.toUpperCase(Locale.ROOT);
        if (code.length() > 64 || hasControl(code)) {
            throw invalid("code must be 1-64 characters without control characters.");
        }
        return code;
    }

    private static String clean(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.strip();
    }

    private static boolean hasControl(String value) {
        return value.chars().anyMatch(Character::isISOControl);
    }

    /** Whole centavos as a merchant reads them, for the few messages that quote an amount back. */
    private static String pesos(long centavos) {
        return "\u20B1" + java.math.BigDecimal.valueOf(centavos, 2).toPlainString();
    }

    private static void requireCentavos(String field, long value) {
        if (value < 0 || value > MAX_CENTAVOS) {
            throw invalid(field + " must be between 0 and 100000000 centavos.");
        }
    }

    private static OffsetDateTime databaseTime(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Integer nullableInteger(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    private static Long nullableLong(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    private static QualifierScope nullableQualifierScope(ResultSet row) throws SQLException {
        String value = row.getString("qualifier_scope");
        return value == null ? null : QualifierScope.valueOf(value);
    }

    private static Instant nullableInstant(ResultSet row, String column) throws SQLException {
        java.sql.Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static ApiProblemException invalid(String detail) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, detail);
    }

    private static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "Promotion not found.");
    }

    private static ApiProblemException conflict(String detail) {
        return new ApiProblemException(HttpStatus.CONFLICT, detail);
    }

    private static ApiProblemException stale() {
        return conflict("The promotion changed. Refresh and try again.");
    }

    private record Draft(
            String name,
            PromotionType type,
            ActivationMode activation,
            String code,
            StackingPolicy stacking,
            int priority,
            Instant startsAt,
            Instant endsAt,
            long minimumSpendCentavos,
            PromotionRewardRequest reward,
            boolean includeAddOns,
            List<PromotionTargetRequest> targets,
            List<PromotionScheduleRequest> schedules,
            PromotionUsageLimitsRequest usageLimits,
            PromotionComplianceRequest compliance) {
    }

    private record MutationState(String lifecycle, int currentRevision, Integer publishedRevision, long version) {
    }

    /** The usage limits one revision carries; both null means unlimited. */
    private record Limits(Long maximumRedemptions, Long maximumBudgetCentavos) {
    }

    private record PromotionRow(
            UUID id,
            String name,
            String lifecycle,
            PromotionType type,
            ActivationMode activation,
            StackingPolicy stacking,
            int priority,
            Instant startsAt,
            Instant endsAt,
            long minimumSpendCentavos,
            Integer percentageBasisPoints,
            Long fixedDiscountCentavos,
            Long maximumDiscountCentavos,
            boolean includeAddOns,
            Long maximumRedemptions,
            Long maximumBudgetCentavos,
            PermitRequirement permitRequirement,
            String permitAgency,
            String permitNumber,
            LocalDate permitValidFrom,
            LocalDate permitValidUntil,
            Integer buyQuantity,
            QualifierScope qualifierScope,
            Integer rewardQuantity,
            UUID rewardProductId,
            Integer rewardDiscountBasisPoints,
            Long bundlePriceCentavos,
            int currentRevision,
            Integer publishedRevision,
            long version,
            Instant createdAt,
            Instant updatedAt,
            Instant liveStartsAt,
            Instant liveEndsAt,
            Long liveMaximumRedemptions,
            Long liveMaximumBudgetCentavos) {
    }
}
