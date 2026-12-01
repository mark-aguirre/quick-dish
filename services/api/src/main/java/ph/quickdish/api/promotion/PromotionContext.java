package ph.quickdish.api.promotion;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;

/** Trusted checkout facts supplied to the pure promotion evaluator. */
public record PromotionContext(
        TenantId tenantId,
        Instant now,
        Channel channel,
        UUID tableId,
        List<PricedLine> lines,
        String normalizedCode,
        long grossCentavos) {

    public PromotionContext(TenantId tenantId, Instant now, Channel channel, UUID tableId, List<PricedLine> lines,
            String normalizedCode) {
        this(tenantId, now, channel, tableId, copy(lines), normalize(normalizedCode), gross(lines));
    }

    public PromotionContext {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(tableId, "tableId");
        lines = List.copyOf(lines);
        if (grossCentavos < 0) {
            throw new IllegalArgumentException("Promotion gross must not be negative");
        }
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
