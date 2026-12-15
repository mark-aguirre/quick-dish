package ph.quickdish.api.kitchen;

import java.util.List;
import java.util.UUID;

/** Response bodies of the kitchen station API. Immutable, and never an entity. */
public final class KitchenStationViews {
    private KitchenStationViews() {
    }

    /** One station of the signed-in restaurant. */
    public record StationView(UUID id, String name, int displayPosition) {
    }

    /** The restaurant's live stations, in display order. Empty means every order prints one default ticket. */
    public record StationListView(List<StationView> stations) {
    }
}
