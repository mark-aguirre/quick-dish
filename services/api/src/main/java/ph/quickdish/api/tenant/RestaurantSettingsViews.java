package ph.quickdish.api.tenant;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What a restaurant administrator reads back. No view carries a secret, a storage key, a credential, a provider
 * identifier or any restaurant id: the logo is named by its image id, which the console turns into a same-origin
 * URL with the staff product-image route it already uses for dish photos.
 */
public final class RestaurantSettingsViews {

    private RestaurantSettingsViews() {
    }

    /**
     * @param slug read-only; changing it would break every printed QR code
     * @param openNow informational only, computed from the published hours. Hours never stop ordering.
     */
    public record SettingsView(
            String name,
            String slug,
            UUID logoImageId,
            List<OpeningHourView> openingHours,
            String timeZone,
            boolean openNow,
            PaymentMethodsView paymentMethods,
            OrderingStateView ordering,
            Instant updatedAt) {
    }

    public record OpeningHourView(int dayOfWeek, String opensAt, String closesAt) {
    }

    /**
     * @param supported what this restaurant's PayMongo setup enables; empty when no credentials are stored yet
     * @param selected the restaurant's own choice, or null for "follow the setup"
     * @param effective what checkout will actually offer
     */
    public record PaymentMethodsView(List<String> supported, List<String> selected, List<String> effective) {
    }

    public record OrderingStateView(boolean acceptingOrders, Instant pausedAt, String note, Instant updatedAt) {

        static OrderingStateView of(OrderingState state) {
            return new OrderingStateView(state.acceptingOrders(), state.pausedAt(), state.note(),
                    state.updatedAt());
        }
    }
}
