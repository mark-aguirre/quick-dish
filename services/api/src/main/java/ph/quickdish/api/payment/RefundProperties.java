package ph.quickdish.api.payment;

import java.time.Duration;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import ph.quickdish.api.ordering.OrderActionReason;

/**
 * Refund settings ({@code quickdish.refund.*}), validated when the application starts so a missing or unsafe value
 * stops the boot instead of failing the first refund. Messages name the property, never a credential.
 *
 * <p>The per-method table is configuration rather than code because the provider publishes it and may move it: a
 * provider change is then a property change. Each entry carries the <em>documented</em> window, which
 * {@link RefundPolicy} shortens by {@code windowMargin} before it answers, because the provider's clock decides
 * whether a refund is too old, not ours, and a refusal we issue ourselves is a clean {@code 409} rather than a
 * rejection that arrives after a staff member has been told the money was sent.
 *
 * @param windowMargin how much of every documented window to give away, so our refusal comes first
 * @param maxOrderPayable the largest charged payable a refund may be computed for; above it the exact long
 *        proration of a refund's components could overflow. It is also the contract's {@code amountCentavos}
 *        maximum, which is why a configured value above the absolute bound stops the boot: the two cannot drift
 * @param maxOrderGross the same guard on the charged gross, which a promotion of up to 100% makes independent of
 *        the payable
 * @param initialBackoff how long after a refund is committed the safety net may first act on it, and the first
 *        step of its exponential backoff
 * @param maxBackoff the longest that backoff grows to, so a refund the provider keeps refusing is still looked at
 *        on a schedule an operator can predict
 * @param maxAttempts how many times the safety net sends one refund before it is kept as failed
 * @param pendingStaleAfter how long a refund the provider accepted may wait before the net reads it again
 * @param lease how long a worker holds a refund it is acting on
 * @param caps the two targeted money-action caps
 * @param reconciliation the safety net's timer and batch size
 * @param methods the per-method capability table, keyed by the stored payment method, lower case
 * @param providerReasons which provider reason value each of our reason codes is sent as
 */
@ConfigurationProperties("quickdish.refund")
public record RefundProperties(
        @DefaultValue("2d") Duration windowMargin,
        @DefaultValue("2000000000") long maxOrderPayable,
        @DefaultValue("2000000000") long maxOrderGross,
        @DefaultValue("5s") Duration initialBackoff,
        @DefaultValue("5m") Duration maxBackoff,
        @DefaultValue("8") int maxAttempts,
        @DefaultValue("24h") Duration pendingStaleAfter,
        @DefaultValue("30s") Duration lease,
        @DefaultValue Caps caps,
        @DefaultValue Reconciliation reconciliation,
        Map<String, Method> methods,
        Map<OrderActionReason, String> providerReasons) {

    /**
     * The ceiling on both arithmetic bounds, and the maximum the contract declares for a stated refund amount. A
     * configured value above it is refused at startup so the service can never accept an amount the contract
     * forbids, or compute one the {@code long} proration cannot hold.
     */
    public static final long ABSOLUTE_AMOUNT_BOUND = 2_000_000_000L;

    /** The four values the provider documents for a refund reason; the database allows exactly these. */
    public static final Set<String> PROVIDER_REASONS =
            Set.of("duplicate", "fraudulent", "requested_by_customer", "others");

    /** The method a payment with no stored method is refunded under: the tightest documented window of the four. */
    public static final String FALLBACK_METHOD = "unknown";

    public RefundProperties {
        requirePositive(windowMargin, "quickdish.refund.window-margin");
        requireBound(maxOrderPayable, "quickdish.refund.max-order-payable");
        requireBound(maxOrderGross, "quickdish.refund.max-order-gross");
        requirePositive(initialBackoff, "quickdish.refund.initial-backoff");
        requirePositive(maxBackoff, "quickdish.refund.max-backoff");
        if (maxBackoff.compareTo(initialBackoff) < 0) {
            throw new IllegalArgumentException(
                    "quickdish.refund.max-backoff must be at least quickdish.refund.initial-backoff");
        }
        requirePositive(pendingStaleAfter, "quickdish.refund.pending-stale-after");
        requirePositive(lease, "quickdish.refund.lease");
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("quickdish.refund.max-attempts must be 1 or more");
        }
        Objects.requireNonNull(caps, "caps");
        Objects.requireNonNull(reconciliation, "reconciliation");
        methods = mergedMethods(methods, windowMargin);
        providerReasons = mergedProviderReasons(providerReasons);
    }

    /** How long the safety net waits before attempt number {@code failedAttempts + 1}: doubling, capped. */
    Duration backoffAfter(int failedAttempts) {
        Duration delay = initialBackoff;
        for (int attempt = 1; attempt < failedAttempts && delay.compareTo(maxBackoff) < 0; attempt++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(maxBackoff) > 0 ? maxBackoff : delay;
    }

    /**
     * What one payment method may have refunded.
     *
     * @param window the provider's <em>documented</em> window, before {@code windowMargin} is taken off it
     * @param refundable false for a method the provider cannot refund at all
     * @param partial false for a method that allows full refunds only
     * @param partialOnDayOfPayment false for a method whose partial refunds start the day after payment, evaluated
     *        in the one business time zone. A full refund is unaffected, which is why this rule can never block a
     *        cancel
     */
    public record Method(Duration window, Boolean refundable, Boolean partial, Boolean partialOnDayOfPayment) {

        public Method {
            refundable = refundable == null || refundable;
            partial = partial == null || partial;
            partialOnDayOfPayment = partialOnDayOfPayment == null || partialOnDayOfPayment;
        }

        /** A method that may be refunded in full or in part, any day inside its window. */
        static Method of(Duration window) {
            return new Method(window, true, true, true);
        }
    }

    /**
     * The two caps counted from the action trail, on top of the existing staff request budget.
     *
     * @param perRestaurantPerHour money actions one restaurant may take in a rolling hour, on either operation
     * @param perOrder actions one order may carry, all time. It is applied to a refund only: an order that reached
     *        it must still be cancellable, or a live ticket would sit on the board that no staff action can remove
     */
    public record Caps(@DefaultValue("60") int perRestaurantPerHour, @DefaultValue("10") int perOrder) {

        public Caps {
            if (perRestaurantPerHour < 1) {
                throw new IllegalArgumentException(
                        "quickdish.refund.caps.per-restaurant-per-hour must be 1 or more");
            }
            if (perOrder < 1) {
                throw new IllegalArgumentException("quickdish.refund.caps.per-order must be 1 or more");
            }
        }

        /** The production defaults. */
        public static Caps defaults() {
            return new Caps(60, 10);
        }
    }

    /**
     * The safety net's own timer, which decides rather than only noting, unlike the payment reconciliation job.
     *
     * @param interval how often a pass runs
     * @param batchSize how many refunds one pass leases
     */
    public record Reconciliation(@DefaultValue("PT2M") Duration interval, @DefaultValue("100") int batchSize) {

        public Reconciliation {
            requirePositive(interval, "quickdish.refund.reconciliation.interval");
            if (batchSize < 1) {
                throw new IllegalArgumentException("quickdish.refund.reconciliation.batch-size must be 1 or more");
            }
        }

        /** The production defaults. */
        public static Reconciliation defaults() {
            return new Reconciliation(Duration.ofMinutes(2), 100);
        }
    }

    /** The production defaults, which are the four methods this product stores plus the unknown-method fallback. */
    public static Map<String, Method> defaultMethods() {
        Map<String, Method> defaults = new LinkedHashMap<>();
        defaults.put("card", Method.of(Duration.ofDays(60)));
        defaults.put("gcash", Method.of(Duration.ofDays(180)));
        // Maya allows a partial refund only from midnight after the day of payment; a full one is always allowed.
        defaults.put("paymaya", new Method(Duration.ofDays(365), true, true, false));
        defaults.put("qrph", Method.of(Duration.ofDays(30)));
        defaults.put(FALLBACK_METHOD, Method.of(Duration.ofDays(30)));
        return Map.copyOf(defaults);
    }

    /** The production defaults: only a diner's own cancellation and a duplicate have a provider value of their own. */
    public static Map<OrderActionReason, String> defaultProviderReasons() {
        Map<OrderActionReason, String> defaults = new EnumMap<>(OrderActionReason.class);
        for (OrderActionReason reason : OrderActionReason.values()) {
            defaults.put(reason, switch (reason) {
                case CUSTOMER_CANCELLED -> "requested_by_customer";
                case DUPLICATE_ORDER -> "duplicate";
                default -> "others";
            });
        }
        return Map.copyOf(defaults);
    }

    private static Map<String, Method> mergedMethods(Map<String, Method> configured, Duration windowMargin) {
        Map<String, Method> merged = new LinkedHashMap<>(defaultMethods());
        if (configured != null) {
            configured.forEach((name, method) -> {
                String key = name.toLowerCase(Locale.ROOT);
                String property = "quickdish.refund.methods." + key + ".window";
                if (method == null || method.window() == null) {
                    throw new IllegalArgumentException(property + " is required for a configured method");
                }
                requirePositive(method.window(), property);
                if (method.window().compareTo(windowMargin) <= 0) {
                    throw new IllegalArgumentException(property
                            + " must be longer than quickdish.refund.window-margin");
                }
                merged.put(key, method);
            });
        }
        if (!merged.containsKey(FALLBACK_METHOD)) {
            throw new IllegalArgumentException("quickdish.refund.methods." + FALLBACK_METHOD + " must stay defined: "
                    + "a payment whose method the provider never reported is refunded under it");
        }
        return Map.copyOf(merged);
    }

    private static Map<OrderActionReason, String> mergedProviderReasons(Map<OrderActionReason, String> configured) {
        Map<OrderActionReason, String> merged = new EnumMap<>(defaultProviderReasons());
        if (configured != null) {
            configured.forEach((reason, value) -> {
                if (value == null || !PROVIDER_REASONS.contains(value)) {
                    throw new IllegalArgumentException("quickdish.refund.provider-reasons." + reason
                            + " must be one of " + PROVIDER_REASONS);
                }
                merged.put(reason, value);
            });
        }
        return Map.copyOf(merged);
    }

    private static void requirePositive(Duration value, String property) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(property + " must be a positive duration");
        }
    }

    private static void requireBound(long value, String property) {
        if (value < 100 || value > ABSOLUTE_AMOUNT_BOUND) {
            throw new IllegalArgumentException(property + " must be between 100 and " + ABSOLUTE_AMOUNT_BOUND
                    + " centavos, the bound the contract declares and the exact proration can hold");
        }
    }
}
