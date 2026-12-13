package ph.quickdish.api.tenant;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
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
    private final OpeningHourRepository openingHours;

    RestaurantDirectory(RestaurantRepository restaurants, OpeningHourRepository openingHours) {
        this.restaurants = restaurants;
        this.openingHours = openingHours;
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

    /**
     * What a restaurant shows to its customers, together with its accepting-orders switch so the ordering path
     * answers the pause question from the row it already read.
     *
     * @param pauseNote the restaurant's own diner-facing message, or null for the default one
     */
    public record RestaurantIdentity(String name, String slug, boolean acceptingOrders, String pauseNote) {
    }

    /**
     * What a diner's menu shows about the restaurant itself: its profile, whether it is taking orders, and today's
     * published hours. Empty when the restaurant does not exist or is not active.
     *
     * @param logoImageId one of this restaurant's own images, or null when it set no logo
     * @param openNow informational only, computed from the published hours. Hours never stop ordering.
     */
    public record PublicProfile(
            String name,
            String slug,
            UUID logoImageId,
            boolean acceptingOrders,
            String pauseNote,
            boolean openNow,
            List<OpeningWindow> today) {
    }

    /** One of today's windows as local clock text, {@code HH:MM} (and {@code 24:00} for midnight). */
    public record OpeningWindow(String opensAt, String closesAt) {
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
                .map(RestaurantDirectory::identity);
    }

    /**
     * The public identity of a restaurant, or empty when it does not exist or is not active. Used when a
     * customer-facing request has already been resolved to a tenant (for example by a table's scene token).
     */
    @Transactional(readOnly = true)
    public Optional<RestaurantIdentity> findActiveIdentity(TenantId tenant) {
        return restaurants.findById(tenant.value())
                .filter(Restaurant::isActive)
                .map(RestaurantDirectory::identity);
    }

    /**
     * The restaurant block of a diner's menu: profile, ordering switch and today's published hours, all read in one
     * transaction. Only today's windows are published: the diner is at the table now.
     *
     * @param at the instant to answer "open now" and "today" for, in Asia/Manila
     */
    @Transactional(readOnly = true)
    public Optional<PublicProfile> findPublicProfile(TenantId tenant, Instant at) {
        return restaurants.findById(tenant.value())
                .filter(Restaurant::isActive)
                .map(restaurant -> {
                    List<OpeningHours.Window> today = openingHours
                            .findByRestaurantIdAndDayOfWeekOrderByOpensMinuteAsc(
                                    tenant.value(), (short) OpeningHours.dayOfWeek(at))
                            .stream()
                            .map(OpeningHour::window)
                            .toList();
                    return new PublicProfile(restaurant.getName(), restaurant.getSlug(),
                            restaurant.getLogoImageId(), restaurant.isAcceptingOrders(),
                            restaurant.getOrderingPauseNote(), OpeningHours.openAt(at, today),
                            today.stream().map(RestaurantDirectory::window).toList());
                });
    }

    private static RestaurantIdentity identity(Restaurant restaurant) {
        return new RestaurantIdentity(restaurant.getName(), restaurant.getSlug(), restaurant.isAcceptingOrders(),
                restaurant.getOrderingPauseNote());
    }

    private static OpeningWindow window(OpeningHours.Window window) {
        return new OpeningWindow(OpeningHours.format(window.opensMinute()),
                OpeningHours.format(window.closesMinute()));
    }
}
