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
     * @param serviceChargeRateBasisPoints the dine-in service charge rate in force, which a new order snapshots
     *        from the same locked row rather than reading again later
     * @param orderingMode which payment model the restaurant runs, read from that same locked row so the ordering
     *        path decides between a checkout and a round with no extra query and no race
     */
    public record RestaurantIdentity(String name, String slug, boolean acceptingOrders, String pauseNote,
            int serviceChargeRateBasisPoints, OrderingMode orderingMode) {
    }

    /**
     * What a diner's menu shows about the restaurant itself: its profile, whether it is taking orders, and today's
     * published hours. Empty when the restaurant does not exist or is not active.
     *
     * @param logoImageId one of this restaurant's own images, or null when it set no logo
     * @param openNow informational only, computed from the published hours. Hours never stop ordering.
     * @param vatRegistered whether the listed prices carry VAT, which is the only thing a diner is told about the
     *        restaurant's tax identity
     * @param orderingMode which flow the diner's app renders: today's checkout, or the table's running tab
     */
    public record PublicProfile(
            String name,
            String slug,
            UUID logoImageId,
            boolean acceptingOrders,
            String pauseNote,
            boolean openNow,
            boolean vatRegistered,
            OrderingMode orderingMode,
            List<OpeningWindow> today,
            PrivacyPolicyStore.ControllerIdentity privacy) {

        /** Compatibility constructor for the call sites that predate the published privacy notice. */
        public PublicProfile(String name, String slug, UUID logoImageId, boolean acceptingOrders, String pauseNote,
                boolean openNow, boolean vatRegistered, OrderingMode orderingMode, List<OpeningWindow> today) {
            this(name, slug, logoImageId, acceptingOrders, pauseNote, openNow, vatRegistered, orderingMode, today,
                    new PrivacyPolicyStore.ControllerIdentity(name, null, PrivacyProgram.CLAIM_EVIDENCE_DEFAULT_DAYS,
                            5, null, null));
        }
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
                    PrivacyProgram program = restaurant.privacyProgram();
                    return new PublicProfile(restaurant.getName(), restaurant.getSlug(),
                            restaurant.getLogoImageId(), restaurant.isAcceptingOrders(),
                            restaurant.getOrderingPauseNote(), OpeningHours.openAt(at, today),
                            restaurant.getVatRegistration().vatRegistered(), restaurant.getOrderingMode(),
                            today.stream().map(RestaurantDirectory::window).toList(),
                            // The notice rides in the menu payload, so it has to be part of this profile: a
                            // published notice the menu's ETag does not digest is a notice a cached diner is
                            // answered 304 for, indefinitely, and no reload can fix that.
                            new PrivacyPolicyStore.ControllerIdentity(restaurant.getName(),
                                    PrivacyPolicyStore.contactOf(program),
                                    program.claimEvidenceRetentionDays(), program.claimEvidenceRetentionYears(),
                                    restaurant.getPrivacyNoticeVersion(),
                                    restaurant.getPrivacyNoticePublishedAt()));
                });
    }

    /**
     * The registration every new order of this restaurant is priced under. A restaurant row that is gone while its
     * access token is still valid reads {@code VAT_REGISTERED}, which is how every order it ever placed was priced.
     */
    @Transactional(readOnly = true)
    public VatRegistration vatRegistration(TenantId tenant) {
        return restaurants.findById(tenant.value())
                .map(Restaurant::getVatRegistration)
                .orElse(VatRegistration.VAT_REGISTERED);
    }

    /**
     * The dine-in service charge rate a new order of this restaurant would be charged, in basis points. A
     * restaurant row that is gone reads zero, which is "charges none": a quote must never invent a charge.
     */
    @Transactional(readOnly = true)
    public int serviceChargeRateBasisPoints(TenantId tenant) {
        return restaurants.findById(tenant.value())
                .map(Restaurant::getServiceChargeRateBp)
                .orElse(0);
    }

    /**
     * The legal identity a receipt is issued with: the trade name diners know and the tax identity an
     * administrator entered. Empty when the restaurant does not exist.
     */
    @Transactional(readOnly = true)
    public Optional<LegalIdentity> findLegalIdentity(TenantId tenant) {
        return restaurants.findById(tenant.value())
                .map(restaurant -> new LegalIdentity(restaurant.getName(), restaurant.taxSettings()));
    }

    /**
     * What a receipt freezes about the restaurant that issued it.
     *
     * @param tradeName the name diners know the restaurant by, which is also the fallback registered name
     * @param tax the tax identity as it stands now; a receipt copies it rather than reading it again later
     */
    public record LegalIdentity(String tradeName, TaxSettings tax) {

        /** The registered business name, or the trade name when the restaurant has entered none. */
        public String registeredName() {
            String registered = tax.registeredName();
            return registered == null || registered.isBlank() ? tradeName : registered;
        }
    }

    private static RestaurantIdentity identity(Restaurant restaurant) {
        return new RestaurantIdentity(restaurant.getName(), restaurant.getSlug(), restaurant.isAcceptingOrders(),
                restaurant.getOrderingPauseNote(), restaurant.getServiceChargeRateBp(),
                restaurant.getOrderingMode());
    }

    private static OpeningWindow window(OpeningHours.Window window) {
        return new OpeningWindow(OpeningHours.format(window.opensMinute()),
                OpeningHours.format(window.closesMinute()));
    }
}
