package ph.quickdish.api.diningtable;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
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
import ph.quickdish.api.diningtable.TableRequests.CreateTableRequest;
import ph.quickdish.api.diningtable.TableRequests.RegenerateTokenRequest;
import ph.quickdish.api.diningtable.TableRequests.UpdateTableRequest;
import ph.quickdish.api.diningtable.TableViews.ChairView;
import ph.quickdish.api.diningtable.TableViews.QrDownload;
import ph.quickdish.api.diningtable.TableViews.TablePage;
import ph.quickdish.api.diningtable.TableViews.TableView;

/** Administrator table use cases. Chairs own ordering identities; table changes never rotate chair QR codes. */
@Service
public class TableService {

    private static final Logger LOG = LoggerFactory.getLogger(TableService.class);
    private static final Sort ORDER = Sort.by("label", "id");
    private static final String LABEL_KEY = "dining_tables_restaurant_label_key";
    private static final int DEFAULT_CHAIR_COUNT = 4;

    private final DiningTableRepository tables;
    private final DiningChairRepository chairs;
    private final SceneTokenService scenes;
    private final CustomerLinks links;
    private final AuditTrail audit;
    private final Clock clock;

    TableService(DiningTableRepository tables, DiningChairRepository chairs, SceneTokenService scenes,
            CustomerLinks links, AuditTrail audit, Clock clock) {
        this.tables = tables;
        this.chairs = chairs;
        this.scenes = scenes;
        this.links = links;
        this.audit = audit;
        this.clock = clock;
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_READ')")
    @Transactional(readOnly = true)
    public TablePage list(int page, int size) {
        TenantId tenant = TenantContext.requireTenantId();
        // Tables of the dining room only. The counter service point is where takeout is sold, not a table anyone
        // seats a party at: it has no chairs and no QR code, so listing it would offer an empty QR download.
        Page<DiningTable> result = tables.findByRestaurantIdAndKind(tenant.value(), TableKind.TABLE,
                PageRequest.of(page, size, ORDER));
        return new TablePage(result.getContent().stream().map(table -> toView(table, tenant)).toList(), page, size,
                result.getTotalElements(), result.getTotalPages());
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @Transactional
    public TableView create(CreateTableRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        String label = TableRules.label(request.label());
        List<String> labels = ChairRules.labels(request.chairLabels() == null
                ? java.util.stream.IntStream.rangeClosed(1, DEFAULT_CHAIR_COUNT)
                        .mapToObj(number -> "Chair %02d".formatted(number)).toList()
                : request.chairLabels());
        Instant now = clock.instant();
        Instant expiresAt = TableRules.expiry(request.tokenExpiresAt(), now);
        if (tables.existsByRestaurantIdAndLabelIgnoreCase(tenant.value(), label)) {
            throw labelTaken();
        }
        UUID tableId = UUID.randomUUID();
        DiningTable table = save(DiningTable.create(tenant, tableId, label));
        for (int position = 0; position < labels.size(); position++) {
            UUID chairId = UUID.randomUUID();
            SceneToken token = scenes.issue();
            EncryptedValue sealed = scenes.seal(token, tenant, chairId);
            chairs.saveAndFlush(DiningChair.create(tenant, chairId, tableId, labels.get(position), position, true,
                    null, token, sealed, now, expiresAt));
        }
        audit.record(AuditEvent.TABLE_CREATED, tableId, table.getLabel(),
                AuditDetails.of(AuditEvent.TABLE_CREATED).number("chairCount", labels.size()).build());
        LOG.info("Created dining table chairs={}", labels.size());
        return toView(table, tenant);
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_WRITE')")
    @Transactional
    public TableView update(UUID id, UpdateTableRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        if (request.label() == null && request.active() == null) {
            throw TableRules.invalid("Provide label, active or both.");
        }
        DiningTable table = find(tenant, id);
        List<String> changed = new ArrayList<>(2);
        if (request.label() != null) {
            String label = TableRules.label(request.label());
            if (!label.equals(table.getLabel())) {
                if (tables.existsByRestaurantIdAndLabelIgnoreCaseAndIdNot(tenant.value(), label, id)) {
                    throw labelTaken();
                }
                table.rename(label);
                changed.add("label");
            }
        }
        if (request.active() != null && request.active() != table.isActive()) {
            table.setActive(request.active());
            changed.add("active");
            LOG.info("Dining table {}", request.active() ? "activated" : "deactivated");
        }
        // A write that changes nothing records nothing: the trail answers what moved, not what was submitted.
        if (!changed.isEmpty()) {
            audit.record(AuditEvent.TABLE_UPDATED, table.getId(), table.getLabel(),
                    AuditDetails.of(AuditEvent.TABLE_UPDATED).names("changedFields", changed).build());
        }
        return toView(save(table), tenant);
    }

    /** Compatibility route for older staff clients: rotates the first chair only. */
    @PreAuthorize("hasAuthority('PERM_TABLE_TOKEN_REGENERATE')")
    @Transactional
    public TableView regenerateToken(UUID id, RegenerateTokenRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        DiningTable table = find(tenant, id);
        DiningChair chair = firstChair(tenant, id);
        Instant now = clock.instant();
        Instant expiresAt = TableRules.expiry(request == null ? null : request.tokenExpiresAt(), now);
        SceneToken token = scenes.issue();
        chair.replaceToken(token, scenes.seal(token, tenant, chair.getId()), now, expiresAt);
        chairs.saveAndFlush(chair);
        audit.record(AuditEvent.TABLE_TOKEN_REGENERATED, table.getId(), table.getLabel(), AuditDetails.NONE);
        LOG.info("Regenerated first chair token through compatibility table route");
        return toView(table, tenant);
    }

    /** Compatibility QR route for older staff clients: returns the first chair's labeled QR. */
    @PreAuthorize("hasAuthority('PERM_TABLE_READ')")
    @Transactional(readOnly = true)
    public QrDownload qr(UUID id) {
        TenantId tenant = TenantContext.requireTenantId();
        DiningTable table = find(tenant, id);
        DiningChair chair = firstChair(tenant, id);
        String scene = scenes.open(chair.sealedToken(), tenant, chair.getId());
        return new QrDownload(TableRules.fileName(table.getLabel() + "-" + chair.getLabel()),
                QrSvg.render(links.sceneUrl(scene), table.getLabel(), chair.getLabel()));
    }

    @PreAuthorize("hasAuthority('PERM_TABLE_READ')")
    @Transactional(readOnly = true)
    public String sceneForLocalE2e(UUID id) {
        TenantId tenant = TenantContext.requireTenantId();
        find(tenant, id);
        DiningChair chair = firstChair(tenant, id);
        return scenes.open(chair.sealedToken(), tenant, chair.getId());
    }

    /** Requires every promotion table target to belong to the signed-in restaurant. */
    @PreAuthorize("hasAuthority('PERM_TABLE_READ')")
    @Transactional(readOnly = true)
    public void requirePromotionTargets(Collection<UUID> tableIds) {
        TenantId tenant = TenantContext.requireTenantId();
        if (tableIds.stream().anyMatch(id -> tables.findByIdAndRestaurantId(id, tenant.value()).isEmpty())) {
            throw new ApiProblemException(org.springframework.http.HttpStatus.NOT_FOUND,
                    "Promotion target not found.");
        }
    }

    private DiningChair firstChair(TenantId tenant, UUID tableId) {
        return chairEntities(tenant, tableId).stream().findFirst()
                .orElseThrow(() -> new ApiProblemException(org.springframework.http.HttpStatus.NOT_FOUND,
                        "Chair not found."));
    }

    private List<DiningChair> chairEntities(TenantId tenant, UUID tableId) {
        return chairs.findByTableIdAndRestaurantIdAndArchivedAtIsNullOrderByDisplayOrderAscIdAsc(
                tableId, tenant.value());
    }

    /** The counter service point answers the same 404 another restaurant's table does: it is not a table. */
    private DiningTable find(TenantId tenant, UUID id) {
        return tables.findByIdAndRestaurantId(Objects.requireNonNull(id, "id"), tenant.value())
                .filter(table -> table.getKind() == TableKind.TABLE)
                .orElseThrow(TableRules::notFound);
    }

    private DiningTable save(DiningTable table) {
        try {
            return tables.saveAndFlush(table);
        } catch (DataIntegrityViolationException exception) {
            if (String.valueOf(exception.getMostSpecificCause().getMessage()).contains(LABEL_KEY)) {
                throw labelTaken();
            }
            throw exception;
        }
    }

    private TableView toView(DiningTable table, TenantId tenant) {
        List<ChairView> chairViews = chairEntities(tenant, table.getId()).stream().map(ChairService::toView).toList();
        ChairView first = chairViews.isEmpty() ? null : chairViews.get(0);
        return new TableView(table.getId(), table.getLabel(), table.isActive(),
                first == null ? table.getSceneTokenIssuedAt() : first.tokenIssuedAt(),
                first == null ? table.getSceneTokenExpiresAt() : first.tokenExpiresAt(), table.getCreatedAt(),
                chairViews.size(), (int) chairViews.stream().filter(ChairView::orderingEnabled).count(), chairViews);
    }

    private static ApiProblemException labelTaken() {
        return TableRules.conflict("Another table in this restaurant already has that label.");
    }
}
