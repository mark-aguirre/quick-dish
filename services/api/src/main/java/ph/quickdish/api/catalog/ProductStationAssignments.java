package ph.quickdish.api.catalog;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The product half of {@link CategoryStationAssignments}: {@code products.station_override} and
 * {@code products.station_id} are this feature's columns, so this feature writes them. Removing a station must
 * leave no product overriding to it, because the next whole-document product write would then fail the "must name
 * a live station" rule with a {@code 400} the administrator cannot clear from the form.
 *
 * <p>It is a leaf on this feature's own repository and nothing else, which is what keeps the two features out of a
 * constructor-injection cycle. It runs inside the caller's transaction, which {@link Propagation#MANDATORY}
 * enforces, so there is never a moment where a station is gone and a product still overrides to it.
 */
@Service
public class ProductStationAssignments {

    private final ProductRepository products;

    ProductStationAssignments(ProductRepository products) {
        this.products = products;
    }

    /**
     * Returns the products of this restaurant that override to the station to their category's routing.
     *
     * @return how many products were returned to their category
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int clearStation(TenantId tenant, UUID stationId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(stationId, "stationId");
        List<Product> overriding =
                products.findByRestaurantIdAndStationIdAndDeletedAtIsNull(tenant.value(), stationId);
        overriding.forEach(Product::clearStation);
        return overriding.size();
    }
}
