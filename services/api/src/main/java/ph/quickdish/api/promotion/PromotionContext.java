package ph.quickdish.api.promotion;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.catalog.OrderableProduct;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;

/**
 * Trusted checkout facts supplied to the pure promotion evaluator.
 *
 * @param rewardProducts the orderable state of the products the candidate campaigns may give as a reward, read
 *        from the catalog in the caller's transaction. A reward product the catalog no longer offers is simply
 *        absent, which makes that reward ineligible.
 * @param bundles the bundles the diner filled, already validated against their published revisions, each naming
 *        the lines of {@code lines} it owns
 */
public record PromotionContext(
        TenantId tenantId,
        Instant now,
        Channel channel,
        UUID tableId,
        List<PricedLine> lines,
        String normalizedCode,
        long grossCentavos,
        Map<UUID, OrderableProduct> rewardProducts,
        List<BundleInstance> bundles) {

    public PromotionContext(TenantId tenantId, Instant now, Channel channel, UUID tableId, List<PricedLine> lines,
            String normalizedCode) {
        this(tenantId, now, channel, tableId, lines, normalizedCode, Map.of());
    }

    public PromotionContext(TenantId tenantId, Instant now, Channel channel, UUID tableId, List<PricedLine> lines,
            String normalizedCode, Map<UUID, OrderableProduct> rewardProducts) {
        this(tenantId, now, channel, tableId, lines, normalizedCode, rewardProducts, List.of());
    }

    public PromotionContext(TenantId tenantId, Instant now, Channel channel, UUID tableId, List<PricedLine> lines,
            String normalizedCode, Map<UUID, OrderableProduct> rewardProducts, List<BundleInstance> bundles) {
        this(tenantId, now, channel, tableId, copy(lines), normalize(normalizedCode), gross(lines), rewardProducts,
                bundles);
    }

    public PromotionContext {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(tableId, "tableId");
        lines = List.copyOf(lines);
        rewardProducts = Map.copyOf(rewardProducts);
        bundles = List.copyOf(bundles);
        if (grossCentavos < 0) {
            throw new IllegalArgumentException("Promotion gross must not be negative");
        }
    }

    /**
     * One bundle of the order: which published revision priced it, what the whole bundle costs, and which lines
     * of the priced order the diner chose inside it.
     *
     * @param bundleInstanceId the generated id that keeps two of the same bundle in one order apart
     * @param linePositions the positions in {@link #lines()} the bundle owns, in the order they were chosen
     */
    public record BundleInstance(
            UUID bundleInstanceId,
            UUID promotionId,
            int revisionNumber,
            String promotionName,
            long bundlePriceCentavos,
            List<Integer> linePositions) {

        public BundleInstance {
            Objects.requireNonNull(bundleInstanceId, "bundleInstanceId");
            Objects.requireNonNull(promotionId, "promotionId");
            Objects.requireNonNull(promotionName, "promotionName");
            linePositions = List.copyOf(linePositions);
            if (revisionNumber < 1 || bundlePriceCentavos < 0 || linePositions.isEmpty()) {
                throw new IllegalArgumentException("A bundle instance must name a revision, a price, and its lines");
            }
        }
    }

    /** The orderable reward product, or null when the catalog no longer offers it to this restaurant. */
    OrderableProduct rewardProduct(UUID productId) {
        return productId == null ? null : rewardProducts.get(productId);
    }

    private static List<PricedLine> copy(List<PricedLine> lines) {
        return List.copyOf(Objects.requireNonNull(lines, "lines"));
    }

    private static String normalize(String code) {
        if (code == null) {
            return null;
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        return normalized.isEmpty() ? null : normalized;
    }

    private static long gross(List<PricedLine> lines) {
        Objects.requireNonNull(lines, "lines");
        try {
            long gross = 0;
            for (PricedLine line : lines) {
                long componentTotal = Math.addExact(line.baseTotalCentavos(), line.modifierTotalCentavos());
                if (componentTotal != line.lineTotalCentavos()) {
                    throw new IllegalArgumentException("Priced line components do not reconcile to the line total");
                }
                gross = Math.addExact(gross, line.lineTotalCentavos());
            }
            return gross;
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Promotion component arithmetic overflow", exception);
        }
    }

    public enum Channel {
        DINE_IN_QR
    }
}
