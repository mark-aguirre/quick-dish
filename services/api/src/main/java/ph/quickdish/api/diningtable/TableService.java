package ph.quickdish.api.diningtable;

import java.time.Clock;
import java.time.Instant;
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
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableRequests.CreateTableRequest;
import ph.quickdish.api.diningtable.TableRequests.RegenerateTokenRequest;
import ph.quickdish.api.diningtable.TableRequests.UpdateTableRequest;
import ph.quickdish.api.diningtable.TableViews.QrDownload;
import ph.quickdish.api.diningtable.TableViews.TablePage;
import ph.quickdish.api.diningtable.TableViews.TableView;

/**
 * Staff use cases for dining tables and their QR codes.
 *
 * <p>Every use case requires the {@code ADMIN} role and works only on the restaurant bound in
 * {@link TenantContext} (set from the verified access token); there is no parameter that selects another
 * restaurant, and a table of another restaurant looks exactly like a missing one. Replacing a token is one locked
 * write of the table row, so the old token stops resolving in the same transaction that issues the new one.
 */
@Service
@PreAuthorize("hasRole('ADMIN')")
public class TableService {

    private static final Logger LOG = LoggerFactory.getLogger(TableService.class);
    private static final Sort ORDER = Sort.by("label", "id");
    private static final String LABEL_KEY = "dining_tables_restaurant_label_key";

    private final DiningTableRepository tables;
    private final SceneTokenService scenes;
    private final CustomerLinks links;
    private final Clock clock;

    TableService(DiningTableRepository tables, SceneTokenService scenes, CustomerLinks links, Clock clock) {
        this.tables = tables;
        this.scenes = scenes;
        this.links = links;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public TablePage list(int page, int size) {
        TenantId tenant = TenantContext.requireTenantId();
        Page<DiningTable> result = tables.findByRestaurantId(tenant.value(), PageRequest.of(page, size, ORDER));
        return new TablePage(result.map(TableService::toView).getContent(), page, size, result.getTotalElements(),
                result.getTotalPages());
    }

    @Transactional
    public TableView create(CreateTableRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        String label = TableRules.label(request.label());
        Instant now = clock.instant();
        Instant expiresAt = TableRules.expiry(request.tokenExpiresAt(), now);
        if (tables.existsByRestaurantIdAndLabelIgnoreCase(tenant.value(), label)) {
            throw labelTaken();
        }
        UUID id = UUID.randomUUID();
        SceneToken token = scenes.issue();
        EncryptedValue sealed = scenes.seal(token, tenant, id);
        DiningTable table = save(DiningTable.create(tenant, id, label, token, sealed, now, expiresAt));
        LOG.info("Created dining table restaurantId={} tableId={}", tenant.value(), id);
        return toView(table);
    }

    @Transactional
    public TableView update(UUID id, UpdateTableRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        if (request.label() == null && request.active() == null) {
            throw TableRules.invalid("Provide label, active or both.");
        }
        DiningTable table = find(tenant, id);
        if (request.label() != null) {
            String label = TableRules.label(request.label());
            if (!label.equals(table.getLabel())) {
                if (tables.existsByRestaurantIdAndLabelIgnoreCaseAndIdNot(tenant.value(), label, id)) {
                    throw labelTaken();
                }
                table.rename(label);
            }
        }
        if (request.active() != null && request.active() != table.isActive()) {
            table.setActive(request.active());
            LOG.info("Dining table {} restaurantId={} tableId={}", request.active() ? "activated" : "deactivated",
                    tenant.value(), id);
        }
        return toView(save(table));
    }

    /**
     * Issues a new token for the table and invalidates the old one. The table row is locked first, so concurrent
     * regenerations run one after the other and the hash and sealed copy always belong together.
     */
    @Transactional
    public TableView regenerateToken(UUID id, RegenerateTokenRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        Instant now = clock.instant();
        Instant expiresAt = TableRules.expiry(request == null ? null : request.tokenExpiresAt(), now);
        DiningTable table = tables.findWithLockByIdAndRestaurantId(id, tenant.value())
                .orElseThrow(TableRules::notFound);
        SceneToken token = scenes.issue();
        table.replaceToken(token, scenes.seal(token, tenant, id), now, expiresAt);
        LOG.info("Regenerated scene token restaurantId={} tableId={}", tenant.value(), id);
        return toView(save(table));
    }

    /**
     * The QR code of the table's current token as a downloadable SVG. The encoded address is
     * {@code <CUSTOMER_BASE_URL>/t/<scene>}; the table label is printed under the code, outside the encoded content.
     */
    @Transactional(readOnly = true)
    public QrDownload qr(UUID id) {
        TenantId tenant = TenantContext.requireTenantId();
        DiningTable table = find(tenant, id);
        String scene = scenes.open(table.sealedToken(), tenant, id);
        return new QrDownload(TableRules.fileName(table.getLabel()),
                QrSvg.render(links.sceneUrl(scene), table.getLabel()));
    }

    /** Returns a scene only to the profile-gated, keyed E2E fixture controller. */
    @Transactional(readOnly = true)
    public String sceneForLocalE2e(UUID id) {
        TenantId tenant = TenantContext.requireTenantId();
        DiningTable table = find(tenant, id);
        return scenes.open(table.sealedToken(), tenant, id);
    }

    private DiningTable find(TenantId tenant, UUID id) {
        return tables.findByIdAndRestaurantId(Objects.requireNonNull(id, "id"), tenant.value())
                .orElseThrow(TableRules::notFound);
    }

    /** Writes now so a label clash surfaces as a clean 409 instead of at commit time. */
    private DiningTable save(DiningTable table) {
        try {
            return tables.saveAndFlush(table);
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(LABEL_KEY)) {
                throw labelTaken();
            }
            throw e;
        }
    }

    private static ApiProblemException labelTaken() {
        return TableRules.conflict("Another table in this restaurant already has that label.");
    }

    private static TableView toView(DiningTable table) {
        return new TableView(table.getId(), table.getLabel(), table.isActive(), table.getSceneTokenIssuedAt(),
                table.getSceneTokenExpiresAt(), table.getCreatedAt());
    }
}
