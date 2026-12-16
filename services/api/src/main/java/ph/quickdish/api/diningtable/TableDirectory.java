package ph.quickdish.api.diningtable;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The narrow read another feature uses to name one of a restaurant's tables. The table entity and its repository
 * stay private to this feature, so a caller that needs a table's label gets a record and nothing else.
 *
 * <p>It exists for moving a tab: the target has to be an active table of the same restaurant, and the label it
 * returns is what the tab and the rounds then carry. Another restaurant's id answers exactly what an unknown one
 * answers.
 */
@Service
public class TableDirectory {

    private final DiningTableRepository tables;

    TableDirectory(DiningTableRepository tables) {
        this.tables = tables;
    }

    /** One active table of this restaurant, by the label diners see. */
    public record ActiveTable(UUID id, String label) {
    }

    @Transactional(readOnly = true)
    public Optional<ActiveTable> findActive(TenantId tenant, UUID tableId) {
        Objects.requireNonNull(tenant, "tenant");
        if (tableId == null) {
            return Optional.empty();
        }
        return tables.findByIdAndRestaurantId(tableId, tenant.value())
                .filter(DiningTable::isActive)
                .map(table -> new ActiveTable(table.getId(), table.getLabel()));
    }
}
