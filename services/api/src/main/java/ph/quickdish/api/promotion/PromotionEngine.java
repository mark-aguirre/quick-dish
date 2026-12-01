package ph.quickdish.api.promotion;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.ordering.PricedOrder.PricedModifier;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.FixedAmountReward;
import ph.quickdish.api.promotion.PromotionDefinition.PercentageReward;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionScope;
import ph.quickdish.api.promotion.PromotionDefinition.RecurringWindow;
import ph.quickdish.api.promotion.PromotionDefinition.StackingPolicy;
import ph.quickdish.api.promotion.PromotionDefinition.Target;
import ph.quickdish.api.promotion.PromotionDefinition.TargetPurpose;
import ph.quickdish.api.promotion.PromotionDefinition.TargetType;
import ph.quickdish.api.promotion.PromotionEvaluation.AppliedPromotion;
import ph.quickdish.api.promotion.PromotionEvaluation.CodeOutcome;
import ph.quickdish.api.promotion.PromotionEvaluation.ComponentAdjustment;
import ph.quickdish.api.promotion.PromotionEvaluation.ComponentType;

/** Pure, deterministic evaluation of percentage and fixed merchant promotions. */
@Component
public final class PromotionEngine {

    private static final BigDecimal BASIS_POINT_DIVISOR = BigDecimal.valueOf(10_000);
    private static final Comparator<PromotionDefinition> APPLICATION_ORDER = Comparator
            .comparingInt(PromotionDefinition::priority)
            .thenComparing(PromotionDefinition::promotionId);

    /**
     * Whether {@code now} falls inside the definition's overall window and, when it has recurring windows, inside
     * one of them. Public so published-deal projections answer the same question as pricing.
     */
    public static boolean activeAt(PromotionDefinition definition, Instant now) {
        if (now.isBefore(definition.window().startsAtInclusive())
                || !now.isBefore(definition.window().endsAtExclusive())) {
            return false;
        }
        return recurringWindowEligible(definition, now);
    }

    /** Whether the definition's table targets allow the given table. */
    public static boolean coversTable(PromotionDefinition definition, UUID tableId) {
        return tableEligible(tableId, definition.scope());
    }

    /** Whether the definition's product and category targets cover one menu product. */
    public static boolean coversProduct(PromotionDefinition definition, UUID productId, UUID categoryId) {
        return itemTargetsMatch(definition.scope(), productId, categoryId);
    }

    public PromotionEvaluation evaluate(PromotionContext context, List<PromotionDefinition> candidates) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(candidates, "candidates");
        validateCandidates(context, candidates);

        List<ComponentState> components = components(context.lines());
        List<PromotionDefinition> eligible = candidates.stream()
                .filter(candidate -> generallyEligible(context, candidate))
                .toList();
        List<PromotionDefinition> automatic = eligible.stream()
                .filter(candidate -> candidate.activationMode() == ActivationMode.AUTOMATIC)
                .toList();
        Path noCode = bestAutomaticPath(context, components, automatic);

        if (context.normalizedCode() == null) {
            return evaluation(context.grossCentavos(), noCode, CodeOutcome.NOT_ENTERED);
        }

        List<PromotionDefinition> matchingCodes = eligible.stream()
                .filter(candidate -> candidate.activationMode() == ActivationMode.PROMO_CODE)
                .filter(candidate -> context.normalizedCode().equals(candidate.normalizedCode()))
                .toList();
        Path codePath = bestCodePath(context, components, automatic, matchingCodes);
        if (codePath == null || !containsCodePromotion(codePath, matchingCodes)) {
            return evaluation(context.grossCentavos(), noCode, CodeOutcome.UNAVAILABLE);
        }
        if (codePath.discountCentavos() <= noCode.discountCentavos()) {
            return evaluation(context.grossCentavos(), noCode, CodeOutcome.BETTER_AUTOMATIC_DEAL);
        }
        return evaluation(context.grossCentavos(), codePath, CodeOutcome.APPLIED);
    }

    private static void validateCandidates(PromotionContext context, List<PromotionDefinition> candidates) {
        for (PromotionDefinition candidate : candidates) {
            Objects.requireNonNull(candidate, "candidate");
            if (!candidate.tenantId().equals(context.tenantId())) {
                throw new IllegalArgumentException("Promotion candidate tenant does not match pricing context tenant");
            }
        }
    }

    private static Path bestAutomaticPath(PromotionContext context, List<ComponentState> components,
            List<PromotionDefinition> automatic) {
        List<PromotionDefinition> compatible = automatic.stream()
                .filter(candidate -> candidate.stackingPolicy() == StackingPolicy.COMPATIBLE)
                .sorted(APPLICATION_ORDER)
                .toList();
        Path best = apply(context, components, compatible);
        for (PromotionDefinition exclusive : automatic.stream()
                .filter(candidate -> candidate.stackingPolicy() == StackingPolicy.EXCLUSIVE)
                .sorted(APPLICATION_ORDER).toList()) {
            best = better(best, apply(context, components, List.of(exclusive)));
        }
        return best;
    }

    private static Path bestCodePath(PromotionContext context, List<ComponentState> components,
            List<PromotionDefinition> automatic, List<PromotionDefinition> matchingCodes) {
        Path best = null;
        List<PromotionDefinition> compatibleAutomatic = automatic.stream()
                .filter(candidate -> candidate.stackingPolicy() == StackingPolicy.COMPATIBLE)
                .toList();
        for (PromotionDefinition code : matchingCodes.stream().sorted(APPLICATION_ORDER).toList()) {
            List<PromotionDefinition> pathDefinitions;
            if (code.stackingPolicy() == StackingPolicy.EXCLUSIVE) {
                pathDefinitions = List.of(code);
            } else {
                pathDefinitions = new ArrayList<>(compatibleAutomatic);
                pathDefinitions.add(code);
                pathDefinitions.sort(APPLICATION_ORDER);
            }
            Path candidate = apply(context, components, pathDefinitions);
            best = best == null ? candidate : better(best, candidate);
        }
        return best;
    }

    private static boolean containsCodePromotion(Path path, List<PromotionDefinition> matchingCodes) {
        return path.appliedPromotions().stream().anyMatch(applied -> matchingCodes.stream()
                .anyMatch(code -> code.promotionId().equals(applied.promotionId())));
    }

    private static Path better(Path current, Path candidate) {
        int discountComparison = Long.compare(candidate.discountCentavos(), current.discountCentavos());
        if (discountComparison > 0) {
            return candidate;
        }
        if (discountComparison < 0) {
            return current;
        }
        return pathKey(candidate).compareTo(pathKey(current)) < 0 ? candidate : current;
    }

    private static String pathKey(Path path) {
        return path.appliedPromotions().stream().map(applied -> applied.promotionId().toString())
                .reduce("", (left, right) -> left + right);
    }

    private static Path apply(PromotionContext context, List<ComponentState> initial,
            List<PromotionDefinition> definitions) {
        List<ComponentState> components = initial.stream().map(ComponentState::copy).toList();
        List<AppliedPromotion> applications = new ArrayList<>();
        List<ComponentAdjustment> adjustments = new ArrayList<>();
        long totalDiscount = 0;

        for (PromotionDefinition definition : definitions) {
            List<ComponentState> eligible = components.stream()
                    .filter(component -> component.remainingCentavos > 0)
                    .filter(component -> componentEligible(component, definition.scope()))
                    .toList();
            long eligibleTotal = eligible.stream().mapToLong(component -> component.remainingCentavos).sum();
            long discount = rewardDiscount(definition, eligibleTotal);
            if (discount == 0) {
                continue;
            }
            allocate(definition.promotionId(), discount, eligible, adjustments);
            totalDiscount = Math.addExact(totalDiscount, discount);
            applications.add(new AppliedPromotion(definition.promotionId(), definition.revisionNumber(),
                    definition.name(), definition.type(), definition.activationMode(), discount));
        }
        return new Path(totalDiscount, applications, adjustments);
    }

    private static long rewardDiscount(PromotionDefinition definition, long eligibleTotal) {
        if (eligibleTotal <= 0) {
            return 0;
        }
        long reward;
        if (definition.reward() instanceof PercentageReward percentage) {
            reward = BigDecimal.valueOf(eligibleTotal)
                    .multiply(BigDecimal.valueOf(percentage.basisPoints()))
                    .divide(BASIS_POINT_DIVISOR, 0, RoundingMode.HALF_UP)
                    .longValueExact();
            if (percentage.maximumDiscountCentavos() != null) {
                reward = Math.min(reward, percentage.maximumDiscountCentavos());
            }
        } else if (definition.reward() instanceof FixedAmountReward fixed) {
            reward = fixed.discountCentavos();
        } else {
            throw new IllegalArgumentException("Unsupported promotion reward type");
        }
        return Math.min(reward, eligibleTotal);
    }

    private static void allocate(UUID promotionId, long discount, List<ComponentState> components,
            List<ComponentAdjustment> adjustments) {
        Map<Integer, List<ComponentState>> componentsByLine = new LinkedHashMap<>();
        for (ComponentState component : components) {
            componentsByLine.computeIfAbsent(component.linePosition, ignored -> new ArrayList<>()).add(component);
        }

        long eligibleTotal = components.stream().mapToLong(component -> component.remainingCentavos).sum();
        BigInteger total = BigInteger.valueOf(eligibleTotal);
        BigInteger reward = BigInteger.valueOf(discount);
        List<LineShare> lineShares = new ArrayList<>();
        long allocated = 0;
        for (Map.Entry<Integer, List<ComponentState>> entry : componentsByLine.entrySet()) {
            long lineTotal = entry.getValue().stream().mapToLong(component -> component.remainingCentavos).sum();
            BigInteger[] division = reward.multiply(BigInteger.valueOf(lineTotal)).divideAndRemainder(total);
            long floor = division[0].longValueExact();
            lineShares.add(new LineShare(entry.getKey(), entry.getValue(), floor, division[1]));
            allocated = Math.addExact(allocated, floor);
        }

        Map<Integer, Long> lineAllocations = new HashMap<>();
        for (LineShare share : lineShares) {
            lineAllocations.put(share.linePosition(), share.floorCentavos());
        }
        List<LineShare> remainderOrder = lineShares.stream().sorted(Comparator
                .comparing(LineShare::remainder).reversed()
                .thenComparingInt(LineShare::linePosition)).toList();
        long remaining = discount - allocated;
        for (int index = 0; index < remaining; index++) {
            int linePosition = remainderOrder.get(index).linePosition();
            lineAllocations.compute(linePosition, (ignored, amount) -> amount + 1);
        }

        for (LineShare share : lineShares) {
            long lineDiscount = lineAllocations.get(share.linePosition());
            if (lineDiscount > 0) {
                allocateWithinLine(promotionId, lineDiscount, share.components(), adjustments);
            }
        }
    }

    private static void allocateWithinLine(UUID promotionId, long discount, List<ComponentState> components,
            List<ComponentAdjustment> adjustments) {
        long eligibleTotal = components.stream().mapToLong(component -> component.remainingCentavos).sum();
        BigInteger total = BigInteger.valueOf(eligibleTotal);
        BigInteger reward = BigInteger.valueOf(discount);
        List<Share> shares = new ArrayList<>();
        long allocated = 0;
        for (ComponentState component : components) {
            BigInteger[] division = reward.multiply(BigInteger.valueOf(component.remainingCentavos))
                    .divideAndRemainder(total);
            long floor = division[0].longValueExact();
            shares.add(new Share(component, floor, division[1]));
            allocated = Math.addExact(allocated, floor);
        }

        long remaining = discount - allocated;
        List<Share> remainderOrder = shares.stream().sorted(Comparator
                .comparing(Share::remainder).reversed()
                .thenComparingInt(share -> share.component().componentPosition)).toList();
        Map<ComponentState, Long> allocations = new HashMap<>();
        for (Share share : shares) {
            allocations.put(share.component(), share.floorCentavos());
        }
        for (int index = 0; index < remaining; index++) {
            ComponentState component = remainderOrder.get(index).component();
            allocations.compute(component, (ignored, amount) -> amount + 1);
        }

        for (ComponentState component : components) {
            long amount = allocations.get(component);
            if (amount == 0) {
                continue;
            }
            component.remainingCentavos = Math.subtractExact(component.remainingCentavos, amount);
            adjustments.add(new ComponentAdjustment(promotionId, component.linePosition, component.type,
                    component.componentId, amount));
        }
    }

    private static boolean generallyEligible(PromotionContext context, PromotionDefinition definition) {
        if (context.channel() != PromotionContext.Channel.DINE_IN_QR
                || context.grossCentavos() < definition.minimumSpendCentavos()) {
            return false;
        }
        if (!activeAt(definition, context.now())) {
            return false;
        }
        return tableEligible(context.tableId(), definition.scope());
    }

    private static boolean recurringWindowEligible(PromotionDefinition definition, Instant now) {
        List<RecurringWindow> recurring = definition.window().recurringWindows();
        if (recurring.isEmpty()) {
            return true;
        }
        ZonedDateTime local = now.atZone(PromotionDefinition.MANILA);
        LocalTime time = local.toLocalTime();
        return recurring.stream().anyMatch(window -> window.dayOfWeek() == local.getDayOfWeek()
                && !time.isBefore(window.startsAtInclusive()) && time.isBefore(window.endsAtExclusive()));
    }

    private static boolean tableEligible(UUID tableId, PromotionScope scope) {
        List<Target> tableTargets = scope.targets().stream()
                .filter(target -> target.type() == TargetType.TABLE).toList();
        boolean excluded = tableTargets.stream().anyMatch(target -> target.purpose() == TargetPurpose.EXCLUDE
                && target.targetId().equals(tableId));
        if (excluded) {
            return false;
        }
        List<Target> included = tableTargets.stream()
                .filter(target -> target.purpose() == TargetPurpose.INCLUDE).toList();
        return included.isEmpty() || included.stream().anyMatch(target -> target.targetId().equals(tableId));
    }

    private static boolean componentEligible(ComponentState component, PromotionScope scope) {
        if (component.type == ComponentType.MODIFIER && !scope.includeAddOns()) {
            return false;
        }
        return itemTargetsMatch(scope, component.productId, component.categoryId);
    }

    private static boolean itemTargetsMatch(PromotionScope scope, UUID productId, UUID categoryId) {
        List<Target> itemTargets = scope.targets().stream()
                .filter(target -> target.type() == TargetType.PRODUCT || target.type() == TargetType.CATEGORY)
                .toList();
        boolean excluded = itemTargets.stream().anyMatch(target -> target.purpose() == TargetPurpose.EXCLUDE
                && targetMatches(target, productId, categoryId));
        if (excluded) {
            return false;
        }
        List<Target> included = itemTargets.stream()
                .filter(target -> target.purpose() == TargetPurpose.INCLUDE).toList();
        return included.isEmpty()
                || included.stream().anyMatch(target -> targetMatches(target, productId, categoryId));
    }

    private static boolean targetMatches(Target target, UUID productId, UUID categoryId) {
        return switch (target.type()) {
            case PRODUCT -> target.targetId().equals(productId);
            case CATEGORY -> target.targetId().equals(categoryId);
            case TABLE -> false;
        };
    }

    private static List<ComponentState> components(List<PricedLine> lines) {
        List<ComponentState> components = new ArrayList<>();
        for (int linePosition = 0; linePosition < lines.size(); linePosition++) {
            PricedLine line = lines.get(linePosition);
            components.add(new ComponentState(linePosition, 0, line.productId(), line.categoryId(),
                    ComponentType.BASE, line.productId(), line.baseTotalCentavos()));
            for (int modifierPosition = 0; modifierPosition < line.modifiers().size(); modifierPosition++) {
                PricedModifier modifier = line.modifiers().get(modifierPosition);
                long amount = Math.multiplyExact(modifier.priceDeltaCentavos(), (long) line.quantity());
                components.add(new ComponentState(linePosition, modifierPosition + 1, line.productId(),
                        line.categoryId(), ComponentType.MODIFIER, modifier.optionId(), amount));
            }
        }
        return components;
    }

    private static PromotionEvaluation evaluation(long gross, Path path, CodeOutcome codeOutcome) {
        return new PromotionEvaluation(gross, path.discountCentavos(), gross - path.discountCentavos(),
                path.appliedPromotions(), path.adjustments(), codeOutcome, List.of());
    }

    private record Path(long discountCentavos, List<AppliedPromotion> appliedPromotions,
            List<ComponentAdjustment> adjustments) {

        private Path {
            appliedPromotions = List.copyOf(appliedPromotions);
            adjustments = List.copyOf(adjustments);
        }
    }

    private record LineShare(int linePosition, List<ComponentState> components, long floorCentavos,
            BigInteger remainder) {
    }

    private record Share(ComponentState component, long floorCentavos, BigInteger remainder) {
    }

    private static final class ComponentState {
        private final int linePosition;
        private final int componentPosition;
        private final UUID productId;
        private final UUID categoryId;
        private final ComponentType type;
        private final UUID componentId;
        private long remainingCentavos;

        private ComponentState(int linePosition, int componentPosition, UUID productId, UUID categoryId,
                ComponentType type, UUID componentId, long remainingCentavos) {
            this.linePosition = linePosition;
            this.componentPosition = componentPosition;
            this.productId = productId;
            this.categoryId = categoryId;
            this.type = type;
            this.componentId = componentId;
            this.remainingCentavos = remainingCentavos;
        }

        private ComponentState copy() {
            return new ComponentState(linePosition, componentPosition, productId, categoryId, type, componentId,
                    remainingCentavos);
        }
    }
}
