package ph.quickdish.api.tenant;

import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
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

    /** What a restaurant shows to its customers: the display name and the public slug. */
    public record RestaurantIdentity(String name, String slug) {
    }

    /**
     * Like {@link #findActiveIdentity}, but takes a shared lock on the restaurant row until the caller's transaction
     * ends. Concurrent readers do not block each other; switching the restaurant off waits for them. Used by checkout
     * so the restaurant is active when the order is stored.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<RestaurantIdentity> lockActiveIdentity(TenantId tenant) {
        return restaurants.findWithShareLockById(tenant.value())
                .filter(Restaurant::isActive)
                .map(restaurant -> new RestaurantIdentity(restaurant.getName(), restaurant.getSlug()));
    }

    /**
     * The public identity of a restaurant, or empty when it does not exist or is not active. Used when a
     * customer-facing request has already been resolved to a tenant (for example by a table's scene token).
     */
    @Transactional(readOnly = true)
    public Optional<RestaurantIdentity> findActiveIdentity(TenantId tenant) {
        return restaurants.findById(tenant.value())
                .filter(Restaurant::isActive)
                .map(restaurant -> new RestaurantIdentity(restaurant.getName(), restaurant.getSlug()));
    }
}
