package ph.quickdish.api.diningtable;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableRequests.AddChairRequest;
import ph.quickdish.api.diningtable.TableRequests.ArchiveChairsRequest;
import ph.quickdish.api.diningtable.TableRequests.RegenerateTokenRequest;
import ph.quickdish.api.diningtable.TableRequests.ReorderChairsRequest;
import ph.quickdish.api.diningtable.TableRequests.UpdateChairRequest;
import ph.quickdish.api.diningtable.TableViews.ChairView;
import ph.quickdish.api.diningtable.TableViews.OrderingLink;
import ph.quickdish.api.diningtable.TableViews.QrDownload;

/** Administrator use cases for chairs and their independent ordering identities. */
@Service
public class ChairService {

    private static final Logger LOG = LoggerFactory.getLogger(ChairService.class);
    private static final String LABEL_KEY = "dining_chairs_table_label_key";
    private static final Set<String> ACTIVE_ORDER_STATUSES = Set.of(
            "AWAITING_PAYMENT", "NEW", "ACCEPTED", "PREPARING", "READY");

    private final DiningTableRepository tables;
    private final DiningChairRepository chairs;
    private final SceneTokenService scenes;
    private final CustomerLinks links;
    private final JdbcClient jdbc;
    private final AuditTrail audit;
    private final Clock clock;

    ChairService(DiningTableRepository tables, DiningChairRepository chairs, SceneTokenService scenes,
            CustomerLinks links, JdbcClient jdbc, AuditTrail audit, Clock clock) {
        this.tables = tables;
        this.chairs = chairs;
        this.scenes = scenes;
        this.links = links;
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_READ')")
    @Transactional(readOnly = true)
    public List<ChairView> list(UUID tableId) {
        TenantId tenant = TenantContext.requireTenantId();
        requireTable(tenant, tableId);
        return current(tenant, tableId).stream().map(ChairService::toView).toList();
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @Transactional
    public ChairView add(UUID tableId, AddChairRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        DiningTable table = tables.findWithLockByIdAndRestaurantId(tableId, tenant.value())
                .orElseThrow(TableRules::notFound);
        List<DiningChair> existing = current(tenant, tableId);
        if (existing.size() >= ChairRules.MAX_PER_TABLE) {
            throw TableRules.invalid("A table may have at most %d chairs.".formatted(ChairRules.MAX_PER_TABLE));
        }
        String label = ChairRules.label(request.label());
        if (chairs.existsByRestaurantIdAndTableIdAndLabelIgnoreCase(tenant.value(), tableId, label)) {
            throw labelTaken();
        }
        Instant now = clock.instant();
        UUID id = UUID.randomUUID();
        SceneToken token = scenes.issue();
        EncryptedValue sealed = scenes.seal(token, tenant, id);
        DiningChair chair = DiningChair.create(tenant, id, tableId, label, existing.size(),
                request.orderingEnabled() == null || request.orderingEnabled(), ChairRules.note(request.internalNote()),
                token, sealed, now, null);
        // A seat is part of how the table is laid out, so the table is the subject an auditor looks the change up
        // under; a chair's own id is the subject only when the act is about that one chair.
        audit.record(AuditEvent.TABLE_UPDATED, tableId, table.getLabel(),
                AuditDetails.of(AuditEvent.TABLE_UPDATED).names("changedFields", List.of("chairs")).build());
        LOG.info("Created dining chair");
        return toView(save(chair));
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @Transactional
    public ChairView update(UUID tableId, UUID chairId, UpdateChairRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        if (request.label() == null && request.orderingEnabled() == null && request.internalNote() == null) {
            throw TableRules.invalid("Provide label, orderingEnabled, internalNote or more than one field.");
        }
        DiningChair chair = find(tenant, tableId, chairId);
        String label = request.label() == null ? chair.getLabel() : ChairRules.label(request.label());
        if (!label.equals(chair.getLabel())
                && chairs.existsByRestaurantIdAndTableIdAndLabelIgnoreCaseAndIdNot(
                        tenant.value(), tableId, label, chairId)) {
            throw labelTaken();
        }
        boolean enabled = request.orderingEnabled() == null ? chair.isOrderingEnabled() : request.orderingEnabled();
        String note = request.internalNote() == null ? chair.getInternalNote() : ChairRules.note(request.internalNote());
        chair.update(label, enabled, note);
        audit.record(AuditEvent.TABLE_UPDATED, tableId, label,
                AuditDetails.of(AuditEvent.TABLE_UPDATED).names("changedFields", List.of("chairs")).build());
        LOG.info("Updated dining chair");
        return toView(save(chair));
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @Transactional
    public List<ChairView> reorder(UUID tableId, ReorderChairsRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        tables.findWithLockByIdAndRestaurantId(tableId, tenant.value()).orElseThrow(TableRules::notFound);
        List<DiningChair> existing = current(tenant, tableId);
        List<UUID> requested = request.chairIds();
        if (requested.size() != existing.size() || new HashSet<>(requested).size() != requested.size()
                || !new HashSet<>(requested).equals(existing.stream().map(DiningChair::getId)
                        .collect(java.util.stream.Collectors.toSet()))) {
            throw TableRules.invalid("chairIds must contain every active chair exactly once.");
        }
        java.util.Map<UUID, DiningChair> byId = existing.stream()
                .collect(java.util.stream.Collectors.toMap(DiningChair::getId, chair -> chair));
        for (int position = 0; position < requested.size(); position++) {
            byId.get(requested.get(position)).reorder(position);
        }
        audit.record(AuditEvent.TABLE_UPDATED, tableId, null,
                AuditDetails.of(AuditEvent.TABLE_UPDATED).names("changedFields", List.of("chairOrder")).build());
        LOG.info("Reordered dining chairs count={}", requested.size());
        return requested.stream().map(byId::get).map(ChairService::toView).toList();
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @Transactional
    public List<ChairView> archive(UUID tableId, ArchiveChairsRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        tables.findWithLockByIdAndRestaurantId(tableId, tenant.value()).orElseThrow(TableRules::notFound);
        List<DiningChair> existing = current(tenant, tableId);
        Set<UUID> selected = new HashSet<>(request.chairIds());
        Set<UUID> available = existing.stream().map(DiningChair::getId).collect(java.util.stream.Collectors.toSet());
        if (selected.size() != request.chairIds().size() || !available.containsAll(selected)) {
            throw TableRules.invalid("Choose existing active chairs from this table.");
        }
        if (existing.size() - selected.size() < ChairRules.MIN_PER_TABLE) {
            throw TableRules.invalid("A table must keep at least one chair.");
        }
        if (hasActiveOrders(tenant, tableId, selected)) {
            throw TableRules.conflict("A chair with an active order cannot be archived.");
        }
        Instant now = clock.instant();
        existing.stream().filter(chair -> selected.contains(chair.getId())).forEach(chair -> chair.archive(now));
        List<DiningChair> remaining = existing.stream().filter(chair -> !selected.contains(chair.getId())).toList();
        for (int position = 0; position < remaining.size(); position++) {
            remaining.get(position).reorder(position);
        }
        existing.stream().filter(chair -> selected.contains(chair.getId())).forEach(chair ->
                audit.record(AuditEvent.CHAIR_ARCHIVED, chair.getId(), chair.getLabel(), AuditDetails.NONE));
        LOG.info("Archived dining chairs count={}", selected.size());
        return remaining.stream().map(ChairService::toView).toList();
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_TOKEN_REGENERATE')")
    @Transactional
    public ChairView regenerateToken(UUID tableId, UUID chairId, RegenerateTokenRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        DiningChair chair = chairs.findWithLockByIdAndTableIdAndRestaurantId(chairId, tableId, tenant.value())
                .filter(candidate -> !candidate.isArchived()).orElseThrow(ChairService::notFound);
        Instant now = clock.instant();
        Instant expiresAt = TableRules.expiry(request == null ? null : request.tokenExpiresAt(), now);
        SceneToken token = scenes.issue();
        chair.replaceToken(token, scenes.seal(token, tenant, chairId), now, expiresAt);
        audit.record(AuditEvent.CHAIR_TOKEN_REGENERATED, chairId, chair.getLabel(), AuditDetails.NONE);
        LOG.info("Regenerated chair scene token");
        return toView(save(chair));
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_READ')")
    @Transactional(readOnly = true)
    public QrDownload qr(UUID tableId, UUID chairId) {
        TenantId tenant = TenantContext.requireTenantId();
        DiningTable table = requireTable(tenant, tableId);
        DiningChair chair = find(tenant, tableId, chairId);
        String scene = scenes.open(chair.sealedToken(), tenant, chairId);
        String fileName = TableRules.fileName(table.getLabel() + "-" + chair.getLabel());
        return new QrDownload(fileName, QrSvg.render(links.sceneUrl(scene), table.getLabel(), chair.getLabel()));
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_READ')")
    @Transactional(readOnly = true)
    public OrderingLink orderingLink(UUID tableId, UUID chairId) {
        TenantId tenant = TenantContext.requireTenantId();
        requireTable(tenant, tableId);
        DiningChair chair = find(tenant, tableId, chairId);
        return new OrderingLink(links.sceneUrl(scenes.open(chair.sealedToken(), tenant, chairId)).toString());
    }

    /** Returns one chair scene only to the profile-gated fixture controller. */
    @PreAuthorize("hasAuthority('PERM_TABLE_READ')")
    @Transactional(readOnly = true)
    public String sceneForLocalE2e(UUID tableId, UUID chairId) {
        TenantId tenant = TenantContext.requireTenantId();
        requireTable(tenant, tableId);
        DiningChair chair = find(tenant, tableId, chairId);
        return scenes.open(chair.sealedToken(), tenant, chairId);
    }

    @Transactional(readOnly = true)
    DiningChair first(UUID tableId, TenantId tenant) {
        requireTable(tenant, tableId);
        return current(tenant, tableId).stream().findFirst().orElseThrow(ChairService::notFound);
    }

    List<DiningChair> current(TenantId tenant, UUID tableId) {
        return chairs.findByTableIdAndRestaurantIdAndArchivedAtIsNullOrderByDisplayOrderAscIdAsc(
                tableId, tenant.value());
    }

    private DiningTable requireTable(TenantId tenant, UUID tableId) {
        return tables.findByIdAndRestaurantId(Objects.requireNonNull(tableId, "tableId"), tenant.value())
                .orElseThrow(TableRules::notFound);
    }

    private DiningChair find(TenantId tenant, UUID tableId, UUID chairId) {
        return chairs.findByIdAndTableIdAndRestaurantId(
                        Objects.requireNonNull(chairId, "chairId"), tableId, tenant.value())
                .filter(chair -> !chair.isArchived()).orElseThrow(ChairService::notFound);
    }

    private DiningChair save(DiningChair chair) {
        try {
            return chairs.saveAndFlush(chair);
        } catch (DataIntegrityViolationException exception) {
            if (String.valueOf(exception.getMostSpecificCause().getMessage()).contains(LABEL_KEY)) {
                throw labelTaken();
            }
            throw exception;
        }
    }

    private boolean hasActiveOrders(TenantId tenant, UUID tableId, Set<UUID> chairIds) {
        return jdbc.sql("select exists (select 1 from orders where restaurant_id = :restaurantId "
                        + "and table_id = :tableId and chair_id in (:chairIds) and status in (:statuses))")
                .param("restaurantId", tenant.value())
                .param("tableId", tableId)
                .param("chairIds", chairIds)
                .param("statuses", ACTIVE_ORDER_STATUSES)
                .query(Boolean.class)
                .single();
    }

    static ChairView toView(DiningChair chair) {
        return new ChairView(chair.getId(), chair.getLabel(), chair.getDisplayOrder(), chair.isOrderingEnabled(),
                chair.getInternalNote(), chair.isArchived(), chair.getSceneTokenIssuedAt(),
                chair.getSceneTokenExpiresAt(), chair.getCreatedAt());
    }

    private static ApiProblemException labelTaken() {
        return TableRules.conflict("Chair labels must be unique within this table.");
    }

    private static ApiProblemException notFound() {
        return new ApiProblemException(org.springframework.http.HttpStatus.NOT_FOUND, "Chair not found.");
    }
}
