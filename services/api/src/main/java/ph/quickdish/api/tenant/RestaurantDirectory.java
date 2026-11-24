package ph.quickdish.api.tenant;

import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Resolves the restaurant a staff member names when signing in. Other features use it instead of the
 * restaurant entity or repository, which stay private to the tenant feature.
 */
@Service
public class RestaurantDirectory {
    private final RestaurantRepository restaurants;

    RestaurantDirectory(RestaurantRepository restaurants) {
        this.restaurants = restaurants;
    }

    /** The one slug normalization used for every lookup: trim and lowercase. */
    public String normalizeSlug(String slug) {
        return Restaurant.normalizeSlug(slug);
    }

    /**
     * Returns the tenant for a login slug when the restaurant exists and is active. Non-ASCII input never
     * matches, so case folding cannot turn look-alike characters (such as the Kelvin sign) into a valid slug.
     */
    @Transactional(readOnly = true)
    public Optional<TenantId> findActiveTenantBySlug(String slug) {
        if (slug == null || !slug.strip().chars().allMatch(c -> c < 0x80)) {
            return Optional.empty();
        }
        return restaurants.findBySlug(normalizeSlug(slug))
                .filter(Restaurant::isActive)
                .map(Restaurant::tenantId);
    }
}
