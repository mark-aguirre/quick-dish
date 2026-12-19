package ph.quickdish.api.diningtable;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The counter a takeout sale is sold at: one {@code dining_tables} row per restaurant with
 * {@link TableKind#COUNTER}, created the first time a takeout order needs it.
 *
 * <p>It exists so that a takeout order is an ordinary order. {@code orders.table_id} and {@code orders.table_label}
 * are not null and are read everywhere a sale is read; attaching the sale to a reserved service point changes not
 * one of those read sites, and "Counter" is a truthful answer to "where was this sold". The row has no chairs and
 * no scene token, so no QR code for it exists and {@link SceneTokenService#resolve} — which reads chairs — can
 * never reach it.
 */
@Service
public class ServicePointService {

    /** The label the counter carries unless the restaurant has named a table that already. */
    static final String COUNTER_LABEL = "Counter";
    /** The label used when a real table already holds {@link #COUNTER_LABEL}, ignoring case. */
    static final String FALLBACK_LABEL = "Counter (POS)";
    /** How far the numbered fallbacks go before this is an operator's problem rather than a cashier's. */
    static final int MAX_LABEL_ATTEMPTS = 20;

    private static final Logger LOG = LoggerFactory.getLogger(ServicePointService.class);

    private final DiningTableRepository tables;

    ServicePointService(DiningTableRepository tables) {
        this.tables = tables;
    }

    /**
     * The restaurant's counter service point, created on first use inside the caller's transaction so that a
     * rolled-back sale leaves no orphan row behind.
     *
     * @return the service point's id and the label the order will snapshot
     * @throws ph.quickdish.api.common.web.ServiceUnavailableException when every candidate label is taken by a real
     *         table, which needs a restaurant to have deliberately named twenty tables after the counter
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ServicePoint counterFor(TenantId tenant) {
        Objects.requireNonNull(tenant, "tenant");
        Optional<DiningTable> existing = tables.findByRestaurantIdAndKind(tenant.value(), TableKind.COUNTER);
        if (existing.isPresent()) {
            return new ServicePoint(existing.get().getId(), existing.get().getLabel());
        }
        UUID id = UUID.randomUUID();
        DiningTable created = tables.saveAndFlush(DiningTable.counter(tenant, id, label(tenant)));
        LOG.info("Counter service point created for takeout sales");
        return new ServicePoint(created.getId(), created.getLabel());
    }

    /**
     * The first label no table of this restaurant holds: {@code Counter}, then {@code Counter (POS)}, then
     * {@code Counter (POS) 2} upward. The comparison ignores case, exactly as the table label rule does.
     */
    private String label(TenantId tenant) {
        if (!tables.existsByRestaurantIdAndLabelIgnoreCase(tenant.value(), COUNTER_LABEL)) {
            return COUNTER_LABEL;
        }
        if (!tables.existsByRestaurantIdAndLabelIgnoreCase(tenant.value(), FALLBACK_LABEL)) {
            return FALLBACK_LABEL;
        }
        for (int suffix = 2; suffix <= MAX_LABEL_ATTEMPTS; suffix++) {
            String candidate = FALLBACK_LABEL + " " + suffix;
            if (!tables.existsByRestaurantIdAndLabelIgnoreCase(tenant.value(), candidate)) {
                return candidate;
            }
        }
        LOG.error("No counter label is free after {} attempts", MAX_LABEL_ATTEMPTS);
        throw TableRules.servicePointUnavailable();
    }

    /**
     * One table of the dining room a staff member named, or empty when it is not this restaurant's, is switched
     * off, or is the counter service point itself. The caller answers the same non-disclosing {@code 404} for all
     * four, so nothing is revealed about which applied.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ServicePoint> diningTable(TenantId tenant, UUID tableId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tableId, "tableId");
        return tables.findByIdAndRestaurantId(tableId, tenant.value())
                .filter(DiningTable::isActive)
                .filter(table -> table.getKind() == TableKind.TABLE)
                .map(table -> new ServicePoint(table.getId(), table.getLabel()));
    }

    /** Where a sale happened, by the restaurant's own records. */
    public record ServicePoint(UUID tableId, String label) {
    }
}
