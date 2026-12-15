package ph.quickdish.api.kitchen;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.CategoryStationAssignments;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.KitchenStationViews.StationListView;
import ph.quickdish.api.kitchen.KitchenStationViews.StationView;

/**
 * The restaurant's own list of places a ticket is routed to. Reading it is open to {@code ADMIN} and
 * {@code KITCHEN}, because the board filters by station and a ticket prints one; changing it is {@code ADMIN}
 * only, because it changes how every order is routed, which is the same class of decision as editing the menu.
 *
 * <p>Every query names the restaurant bound in {@link TenantContext}, which comes from the verified access token;
 * no parameter selects another restaurant, and another restaurant's station is the same {@code 404} as an unknown
 * id. A station is soft-deleted, and the same transaction returns its categories to the default station through
 * {@link CategoryStationAssignments}, so no category is ever left naming a station that is gone.
 */
@Service
@PreAuthorize("hasAnyRole('ADMIN', 'KITCHEN')")
public class KitchenStationService {

    private static final Logger LOG = LoggerFactory.getLogger(KitchenStationService.class);
    private static final String NAME_KEY = "kitchen_stations_name_key";

    private final KitchenStationRepository stations;
    private final CategoryStationAssignments assignments;

    KitchenStationService(KitchenStationRepository stations, CategoryStationAssignments assignments) {
        this.stations = stations;
        this.assignments = assignments;
    }

    /** The signed-in restaurant's live stations, in display order. */
    @Transactional(readOnly = true)
    public StationListView list() {
        TenantId tenant = TenantContext.requireTenantId();
        List<StationView> views = stations
                .findByRestaurantIdAndDeletedAtIsNullOrderByDisplayPositionAscCreatedAtAscIdAsc(tenant.value())
                .stream()
                .map(KitchenStationService::toView)
                .toList();
        return new StationListView(views);
    }

    /**
     * Adds a station.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} for a name or position outside its
     *         limits, {@code 409} when a live station already holds the name or the restaurant is already at its
     *         twelve
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public StationView create(KitchenStationRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        String name = KitchenStationRules.name(request.name());
        int position = KitchenStationRules.position(request.displayPosition());
        if (stations.countByRestaurantIdAndDeletedAtIsNull(tenant.value()) >= KitchenStationRules.MAX_STATIONS) {
            LOG.info("Refused a station beyond the limit of {}", KitchenStationRules.MAX_STATIONS);
            throw KitchenStationRules.limitReached();
        }
        if (stations.existsByRestaurantIdAndNameIgnoreCaseAndDeletedAtIsNull(tenant.value(), name)) {
            throw KitchenStationRules.nameTaken();
        }
        return toView(save(KitchenStation.create(tenant, name, position)));
    }

    /**
     * Replaces the station's name and position.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} for a name or position outside its
     *         limits, {@code 404} for a station the restaurant does not have, {@code 409} when another live
     *         station already holds the name
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public StationView update(UUID id, KitchenStationRequest request) {
        TenantId tenant = TenantContext.requireTenantId();
        String name = KitchenStationRules.name(request.name());
        int position = KitchenStationRules.position(request.displayPosition());
        KitchenStation station = find(tenant, id);
        if (stations.existsByRestaurantIdAndNameIgnoreCaseAndDeletedAtIsNullAndIdNot(tenant.value(), name, id)) {
            throw KitchenStationRules.nameTaken();
        }
        station.update(name, position);
        return toView(save(station));
    }

    /**
     * Removes a station and returns its categories to the default kitchen ticket, in one transaction.
     *
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 404} for a station the restaurant does not
     *         have
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public void delete(UUID id) {
        TenantId tenant = TenantContext.requireTenantId();
        KitchenStation station = find(tenant, id);
        int returned = assignments.clearStation(tenant, station.getId());
        station.softDelete();
        stations.saveAndFlush(station);
        LOG.info("Removed a kitchen station categoriesReturnedToDefault={}", returned);
    }

    private KitchenStation find(TenantId tenant, UUID id) {
        return stations.findByIdAndRestaurantIdAndDeletedAtIsNull(Objects.requireNonNull(id, "id"), tenant.value())
                .orElseThrow(KitchenStationRules::notFound);
    }

    /**
     * The pre-checks above answer the ordinary clash first; this catches the one two administrators can still
     * reach, where both pass the check and the partial unique index decides between them.
     */
    private KitchenStation save(KitchenStation station) {
        try {
            return stations.saveAndFlush(station);
        } catch (DataIntegrityViolationException exception) {
            if (String.valueOf(exception.getMostSpecificCause().getMessage()).contains(NAME_KEY)) {
                LOG.debug("Two station writes raced on the name index");
                throw KitchenStationRules.nameTaken();
            }
            throw exception;
        }
    }

    private static StationView toView(KitchenStation station) {
        return new StationView(station.getId(), station.getName(), station.getDisplayPosition());
    }
}
