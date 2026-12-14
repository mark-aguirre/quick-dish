package ph.quickdish.api.payment;

import java.time.Duration;
import java.util.Map;
import ph.quickdish.api.ordering.OrderActionReason;

/** The refund settings a unit test starts from: the production defaults, with one value changed where it matters. */
final class RefundFixtures {

    private RefundFixtures() {
    }

    /** Exactly what a deployment that configures nothing under {@code quickdish.refund} gets. */
    static RefundProperties properties() {
        return properties(null, null);
    }

    /** The defaults with a per-method table merged over them, the way Spring binding would. */
    static RefundProperties withMethods(Map<String, RefundProperties.Method> methods) {
        return properties(methods, null);
    }

    /** The defaults with the provider reason mapping overridden. */
    static RefundProperties withProviderReasons(Map<OrderActionReason, String> reasons) {
        return properties(null, reasons);
    }

    /** The defaults with the two caps replaced. */
    static RefundProperties withCaps(int perRestaurantPerHour, int perOrder) {
        return new RefundProperties(Duration.ofDays(2), RefundProperties.ABSOLUTE_AMOUNT_BOUND,
                RefundProperties.ABSOLUTE_AMOUNT_BOUND, Duration.ofSeconds(5), Duration.ofMinutes(5), 8,
                Duration.ofHours(24), Duration.ofSeconds(30),
                new RefundProperties.Caps(perRestaurantPerHour, perOrder),
                RefundProperties.Reconciliation.defaults(), null, null);
    }

    static RefundPolicy policy() {
        return new RefundPolicy(properties());
    }

    static RefundPolicy policy(RefundProperties properties) {
        return new RefundPolicy(properties);
    }

    private static RefundProperties properties(Map<String, RefundProperties.Method> methods,
            Map<OrderActionReason, String> reasons) {
        return new RefundProperties(Duration.ofDays(2), RefundProperties.ABSOLUTE_AMOUNT_BOUND,
                RefundProperties.ABSOLUTE_AMOUNT_BOUND, Duration.ofSeconds(5), Duration.ofMinutes(5), 8,
                Duration.ofHours(24), Duration.ofSeconds(30), RefundProperties.Caps.defaults(),
                RefundProperties.Reconciliation.defaults(), methods, reasons);
    }
}
