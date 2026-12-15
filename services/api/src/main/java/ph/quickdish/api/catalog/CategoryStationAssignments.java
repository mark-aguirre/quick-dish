package ph.quickdish.api.catalog;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The mirror of {@code kitchen.StationQuery} on this side of the boundary: {@code categories.station_id} is this
 * feature's column, so this feature writes it. Removing a station must leave none of its categories pointing at
 * it, and the kitchen cannot reach {@link CategoryRepository}, so it asks here instead.
 *
 * <p>It is a leaf on this feature's own repository and nothing else, which is what keeps the two features out of
 * a constructor-injection cycle. It runs inside the caller's transaction, which {@link Propagation#MANDATORY}
 * enforces, so there is never a moment where a station is gone and its categories still name it.
 */
@Service
public class CategoryStationAssignments {

    private final CategoryRepository categories;

    CategoryStationAssignments(CategoryRepository categories) {
        this.categories = categories;
    }

    /**
     * Returns the categories of this restaurant that name the station to the default station.
     *
     * @return how many categories were unassigned
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int clearStation(TenantId tenant, UUID stationId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(stationId, "stationId");
        List<Category> assigned =
                categories.findByRestaurantIdAndStationIdAndDeletedAtIsNull(tenant.value(), stationId);
        assigned.forEach(Category::clearStation);
        return assigned.size();
    }
}
