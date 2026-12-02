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
import ph.quickdish.api.catalog.OrderableProduct;
import ph.quickdish.api.catalog.OrderableProduct.OrderableGroup;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.ordering.PricedOrder.PricedModifier;
import ph.quickdish.api.promotion.PromotionContext.BundleInstance;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.BundleGroup;
import ph.quickdish.api.promotion.PromotionDefinition.BundleReward;
import ph.quickdish.api.promotion.PromotionDefinition.BuyXGetYReward;
import ph.quickdish.api.promotion.PromotionDefinition.FixedAmountReward;
import ph.quickdish.api.promotion.PromotionDefinition.FreeItemReward;
import ph.quickdish.api.promotion.PromotionDefinition.PercentageReward;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionScope;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionDefinition.QualifierScope;
import ph.quickdish.api.promotion.PromotionDefinition.RecurringWindow;
import ph.quickdish.api.promotion.PromotionDefinition.StackingPolicy;
import ph.quickdish.api.promotion.PromotionDefinition.Target;
import ph.quickdish.api.promotion.PromotionDefinition.TargetPurpose;
import ph.quickdish.api.promotion.PromotionDefinition.TargetType;
import ph.quickdish.api.promotion.PromotionEvaluation.AppliedPromotion;
import ph.quickdish.api.promotion.PromotionEvaluation.CodeOutcome;
import ph.quickdish.api.promotion.PromotionEvaluation.ComponentAdjustment;
import ph.quickdish.api.promotion.PromotionEvaluation.ComponentType;
import ph.quickdish.api.promotion.PromotionEvaluation.RewardLine;

/** Pure, deterministic evaluation of merchant promotions: amount discounts, Buy X Get Y, and free items. */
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

    /**
     * Whether one bundle group allows a product. A group names products, whole categories, or both; nothing else
     * may be chosen inside it. Public so the quote and checkout validate a selection with the same rule pricing
     * uses.
     */
    public static boolean groupAllows(BundleGroup group, UUID productId, UUID categoryId) {
        return group.targets().stream().anyMatch(target -> switch (target.type()) {
            case PRODUCT -> target.targetId().equals(productId);
            case CATEGORY -> target.targetId().equals(categoryId);
            case TABLE -> false;
        });
    }


    /** The product one definition gives as a reward, or null when it gives an amount or a cart unit. */
    public static UUID rewardProductId(PromotionDefinition definition) {
        return switch (definition.reward()) {
            case PercentageReward ignored -> null;
            case FixedAmountReward ignored -> null;
            case BundleReward ignored -> null;
            case BuyXGetYReward buyXGetY -> buyXGetY.rewardProductId();
            case FreeItemReward freeItem -> freeItem.rewardProductId();
        };
    }

    public PromotionEvaluation evaluate(PromotionContext context, List<PromotionDefinition> candidates) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(candidates, "candidates");
        validateCandidates(context, candidates);

        List<ComponentState> components = components(context.lines(), bundledLines(context, candidates));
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
        if (!strictlyBetterForDiner(codePath, noCode)) {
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

    /**
     * The better of two paths for the diner: the one that leaves the least to pay. A reward item adds its own
     * catalog gross to the order, so the paths are compared by what the diner actually pays, and only then by the
     * discount, which is what makes a free item win against paying the same amount for nothing.
     */
    private static Path better(Path current, Path candidate) {
        int payableComparison = Long.compare(candidate.payableEffectCentavos(), current.payableEffectCentavos());
        if (payableComparison != 0) {
            return payableComparison < 0 ? candidate : current;
        }
        int discountComparison = Long.compare(candidate.discountCentavos(), current.discountCentavos());
        if (discountComparison != 0) {
            return discountComparison > 0 ? candidate : current;
        }
        return pathKey(candidate).compareTo(pathKey(current)) < 0 ? candidate : current;
    }

    /**
     * Whether the entered code really gains the diner something: it must leave less to pay, or leave the same to
     * pay while giving more away, which is what an added free item does. A code that only matches what today's
     * automatic deals already give is not applied, and the diner never pays more for having entered it.
     */
    private static boolean strictlyBetterForDiner(Path candidate, Path current) {
        if (candidate.payableEffectCentavos() != current.payableEffectCentavos()) {
            return candidate.payableEffectCentavos() < current.payableEffectCentavos();
        }
        return candidate.discountCentavos() > current.discountCentavos();
    }

    private static String pathKey(Path path) {
        return path.appliedPromotions().stream().map(applied -> applied.promotionId().toString())
                .reduce("", (left, right) -> left + right);
    }

    private static Path apply(PromotionContext context, List<ComponentState> initial,
            List<PromotionDefinition> definitions) {
        List<ComponentState> components = new ArrayList<>(initial.stream().map(ComponentState::copy).toList());
        List<AppliedPromotion> applications = new ArrayList<>();
        List<ComponentAdjustment> adjustments = new ArrayList<>();
        List<RewardLine> rewardLines = new ArrayList<>();
        long totalDiscount = 0;
        long rewardGross = 0;

        for (PromotionDefinition definition : definitions) {
            long discount = switch (definition.reward()) {
                case PercentageReward percentage ->
                        applyAmountReward(definition, percentage, components, adjustments);
                case FixedAmountReward fixed -> applyAmountReward(definition, fixed, components, adjustments);
                case BuyXGetYReward buyXGetY -> applyBuyXGetY(context, definition, buyXGetY, components,
                        adjustments, rewardLines, context.lines().size());
                case FreeItemReward freeItem -> applyFreeItem(context, definition, freeItem, components,
                        adjustments, rewardLines, context.lines().size());
                case BundleReward ignored -> applyBundle(context, definition, components, adjustments);
            };
            if (discount == 0) {
                continue;
            }
            totalDiscount = Math.addExact(totalDiscount, discount);
            rewardGross = rewardLines.stream().mapToLong(RewardLine::grossCentavos).sum();
            applications.add(new AppliedPromotion(definition.promotionId(), definition.revisionNumber(),
                    definition.name(), definition.type(), definition.activationMode(), discount));
        }
        return new Path(totalDiscount, rewardGross, applications, adjustments, rewardLines);
    }

    /** A percentage or fixed reward taken off every eligible component, allocated by largest remainder. */
    private static long applyAmountReward(PromotionDefinition definition, PromotionDefinition.Reward reward,
            List<ComponentState> components, List<ComponentAdjustment> adjustments) {
        List<ComponentState> eligible = components.stream()
                .filter(component -> component.remainingCentavos > 0)
                .filter(component -> componentEligible(component, definition))
                .toList();
        long eligibleTotal = eligible.stream().mapToLong(component -> component.remainingCentavos).sum();
        long discount = rewardDiscount(reward, eligibleTotal);
        if (discount == 0) {
            return 0;
        }
        allocate(definition.promotionId(), discount, eligible, adjustments);
        return discount;
    }

    /**
     * Buy X Get Y. The qualifying units are the cart's own eligible base units; the reward units are the cheapest
     * of them, so a diner never loses the cheaper unit to pay for the dearer one. A named reward product the cart
     * does not contain is added as a new line, which is how "buy two milk teas, get an iced tea" works, and only
     * when the campaign gives that line away in full; a partial reward discount applies to a unit the diner
     * already chose and earns nothing otherwise.
     */
    private static long applyBuyXGetY(PromotionContext context, PromotionDefinition definition,
            BuyXGetYReward reward, List<ComponentState> components, List<ComponentAdjustment> adjustments,
            List<RewardLine> rewardLines, int cartLineCount) {
        List<Unit> pool = qualifyingUnits(components, definition,
                reward.qualifierScope() == QualifierScope.REWARD_PRODUCT ? reward.rewardProductId() : null);
        if (pool.isEmpty()) {
            return 0;
        }
        List<Unit> candidates = reward.rewardProductId() == null ? pool
                : pool.stream().filter(unit -> reward.rewardProductId().equals(unit.productId())).toList();
        if (!candidates.isEmpty()) {
            int groups = pool.size() / (reward.buyQuantity() + reward.rewardQuantity());
            int rewardUnits = Math.min(groups * reward.rewardQuantity(), candidates.size());
            if (rewardUnits == 0) {
                return 0;
            }
            List<Unit> chosen = cheapestFirst(candidates).subList(0, rewardUnits);
            return discountCartUnits(definition.promotionId(), chosen, reward.rewardDiscountBasisPoints(),
                    components, adjustments);
        }
        OrderableProduct product = context.rewardProduct(reward.rewardProductId());
        if (!autoAddable(product)) {
            return 0;
        }
        int groups = pool.size() / reward.buyQuantity();
        int quantity = Math.min(groups * reward.rewardQuantity(), PromotionDefinition.MAX_LINE_QUANTITY);
        if (quantity == 0) {
            return 0;
        }
        return addRewardLine(definition, product, quantity, reward.rewardDiscountBasisPoints(), components,
                adjustments, rewardLines, cartLineCount);
    }

    /**
     * A free item. The conditions (minimum spend, schedule, table, and the items the campaign names) decide
     * whether the order qualifies; the reward itself is always the named product, added to the order at catalog
     * gross and given away in full.
     */
    private static long applyFreeItem(PromotionContext context, PromotionDefinition definition,
            FreeItemReward reward, List<ComponentState> components, List<ComponentAdjustment> adjustments,
            List<RewardLine> rewardLines, int cartLineCount) {
        if (qualifyingUnits(components, definition, null).isEmpty()) {
            return 0;
        }
        OrderableProduct product = context.rewardProduct(reward.rewardProductId());
        if (!autoAddable(product)) {
            return 0;
        }
        return addRewardLine(definition, product, reward.quantity(), 10_000, components, adjustments, rewardLines,
                cartLineCount);
    }

    /**
     * A bundle. Each bundle the diner filled is priced on its own: the chosen items keep their catalog prices,
     * and what the bundle saves is the difference between their normal base total and the bundle's fixed price,
     * allocated across those base components by largest remainder. Selected modifiers are not part of the bundle
     * price, so they stay payable, and a bundle never takes a component below zero.
     */
    private static long applyBundle(PromotionContext context, PromotionDefinition definition,
            List<ComponentState> components, List<ComponentAdjustment> adjustments) {
        long total = 0;
        for (BundleInstance instance : context.bundles()) {
            if (!instance.promotionId().equals(definition.promotionId())
                    || instance.revisionNumber() != definition.revisionNumber()) {
                continue;
            }
            List<ComponentState> base = components.stream()
                    .filter(component -> component.type == ComponentType.BASE && !component.rewardGenerated)
                    .filter(component -> component.remainingCentavos > 0)
                    .filter(component -> instance.linePositions().contains(component.linePosition))
                    .toList();
            long baseTotal = base.stream().mapToLong(component -> component.remainingCentavos).sum();
            long discount = Math.max(baseTotal - instance.bundlePriceCentavos(), 0);
            if (discount == 0) {
                continue;
            }
            allocate(definition.promotionId(), discount, base, adjustments);
            total = Math.addExact(total, discount);
        }
        return total;
    }

    /**
     * Which lines of the order a bundle already priced, and under which stacking policy that bundle was
     * published. A component of such a line is left to the bundle alone unless both the bundle and the other
     * campaign are compatible, so an item reward cannot also give away what the bundle price already covers.
     */
    private static Map<Integer, StackingPolicy> bundledLines(PromotionContext context,
            List<PromotionDefinition> candidates) {
        if (context.bundles().isEmpty()) {
            return Map.of();
        }
        Map<Integer, StackingPolicy> bundled = new HashMap<>();
        for (BundleInstance instance : context.bundles()) {
            StackingPolicy stacking = candidates.stream()
                    .filter(candidate -> candidate.promotionId().equals(instance.promotionId()))
                    .filter(candidate -> candidate.revisionNumber() == instance.revisionNumber())
                    .map(PromotionDefinition::stackingPolicy)
                    .findFirst()
                    .orElse(StackingPolicy.EXCLUSIVE);
            instance.linePositions().forEach(position -> bundled.put(position, stacking));
        }
        return bundled;
    }

    /** Whether one campaign must leave a bundled component to the bundle that already priced it. */
    private static boolean bundleBlocked(ComponentState component, PromotionDefinition definition) {
        if (component.bundleStacking == null || definition.type() == PromotionType.BUNDLE) {
            return false;
        }
        return component.bundleStacking != StackingPolicy.COMPATIBLE
                || definition.stackingPolicy() != StackingPolicy.COMPATIBLE;
    }

    /** The cart's eligible, still payable base units, optionally narrowed to one product. */
    private static List<Unit> qualifyingUnits(List<ComponentState> components, PromotionDefinition definition,
            UUID onlyProductId) {
        List<Unit> units = new ArrayList<>();
        for (ComponentState component : components) {
            if (component.type != ComponentType.BASE || component.rewardGenerated
                    || component.remainingCentavos <= 0 || component.unitAmountCentavos <= 0) {
                continue;
            }
            if (bundleBlocked(component, definition)) {
                continue;
            }
            if (!itemTargetsMatch(definition.scope(), component.productId, component.categoryId)) {
                continue;
            }
            if (onlyProductId != null && !onlyProductId.equals(component.productId)) {
                continue;
            }
            for (int unit = 0; unit < component.quantity; unit++) {
                units.add(new Unit(component, unit));
            }
        }
        return units;
    }

    /** Cheapest unit first; equal prices keep the cart's own order, so the choice never depends on a map. */
    private static List<Unit> cheapestFirst(List<Unit> units) {
        return units.stream().sorted(Comparator
                .comparingLong(Unit::unitPriceCentavos)
                .thenComparingInt(unit -> unit.component().linePosition)
                .thenComparingInt(unit -> unit.component().componentPosition)
                .thenComparingInt(Unit::unitIndex)).toList();
    }

    /** Takes the reward off the chosen cart units, never below what is left of the line it belongs to. */
    private static long discountCartUnits(UUID promotionId, List<Unit> chosen, int basisPoints,
            List<ComponentState> components, List<ComponentAdjustment> adjustments) {
        Map<ComponentState, Long> perComponent = new HashMap<>();
        long total = 0;
        for (Unit unit : chosen) {
            long already = perComponent.getOrDefault(unit.component(), 0L);
            long room = unit.component().remainingCentavos - already;
            long amount = Math.min(basisPointAmount(unit.unitPriceCentavos(), basisPoints), Math.max(room, 0));
            if (amount <= 0) {
                continue;
            }
            perComponent.put(unit.component(), already + amount);
            total = Math.addExact(total, amount);
        }
        for (ComponentState component : components) {
            Long amount = perComponent.get(component);
            if (amount == null || amount == 0) {
                continue;
            }
            component.remainingCentavos = Math.subtractExact(component.remainingCentavos, amount);
            adjustments.add(new ComponentAdjustment(promotionId, component.linePosition, component.type,
                    component.componentId, amount));
        }
        return total;
    }

    /**
     * Adds one reward line at catalog gross with the campaign's adjustment on it, and returns that adjustment. A
     * line the diner never chose is only ever a giveaway: a reward that would leave any part of the added item
     * payable is not applied at all, because putting a dish on the order and charging for it would raise the
     * amount due above the no-promotion price. That keeps every path's payable effect at or below zero, which is
     * what lets {@code better} compare paths by what the diner pays.
     */
    private static long addRewardLine(PromotionDefinition definition, OrderableProduct product, int quantity,
            int basisPoints, List<ComponentState> components, List<ComponentAdjustment> adjustments,
            List<RewardLine> rewardLines, int cartLineCount) {
        long unitPrice = product.priceCentavos();
        long gross = Math.multiplyExact(unitPrice, (long) quantity);
        long discount = Math.min(Math.multiplyExact(basisPointAmount(unitPrice, basisPoints), (long) quantity),
                gross);
        if (discount <= 0 || discount < gross) {
            return 0;
        }
        int linePosition = cartLineCount + rewardLines.size();
        ComponentState component = new ComponentState(linePosition, 0, product.id(), product.categoryId(),
                ComponentType.BASE, product.id(), gross - discount, quantity, unitPrice, true, null);
        components.add(component);
        adjustments.add(new ComponentAdjustment(definition.promotionId(), linePosition, ComponentType.BASE,
                product.id(), discount));
        rewardLines.add(new RewardLine(linePosition, definition.promotionId(), definition.name(), product.id(),
                quantity, unitPrice, discount));
        return discount;
    }

    /**
     * Whether a reward product may be put on an order without the diner choosing anything. A product the catalog
     * no longer offers, or one with a required choice such as a size, is never added for them.
     */
    private static boolean autoAddable(OrderableProduct product) {
        return product != null
                && product.groups().stream().mapToInt(OrderableGroup::minSelections).noneMatch(min -> min > 0);
    }

    private static long rewardDiscount(PromotionDefinition.Reward reward, long eligibleTotal) {
        if (eligibleTotal <= 0) {
            return 0;
        }
        long amount;
        if (reward instanceof PercentageReward percentage) {
            amount = basisPointAmount(eligibleTotal, percentage.basisPoints());
            if (percentage.maximumDiscountCentavos() != null) {
                amount = Math.min(amount, percentage.maximumDiscountCentavos());
            }
        } else if (reward instanceof FixedAmountReward fixed) {
            amount = fixed.discountCentavos();
        } else {
            throw new IllegalArgumentException("Unsupported promotion reward type");
        }
        return Math.min(amount, eligibleTotal);
    }

    /** A rate of an amount in whole centavos, rounded half up, which is the only rounding promotions use. */
    private static long basisPointAmount(long amount, int basisPoints) {
        return BigDecimal.valueOf(amount)
                .multiply(BigDecimal.valueOf(basisPoints))
                .divide(BASIS_POINT_DIVISOR, 0, RoundingMode.HALF_UP)
                .longValueExact();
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

    private static boolean componentEligible(ComponentState component, PromotionDefinition definition) {
        if (component.rewardGenerated) {
            // A line another promotion gave away is not discounted again.
            return false;
        }
        if (bundleBlocked(component, definition)) {
            return false;
        }
        PromotionScope scope = definition.scope();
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

    private static List<ComponentState> components(List<PricedLine> lines,
            Map<Integer, StackingPolicy> bundledLines) {
        List<ComponentState> components = new ArrayList<>();
        for (int linePosition = 0; linePosition < lines.size(); linePosition++) {
            PricedLine line = lines.get(linePosition);
            StackingPolicy bundled = bundledLines.get(linePosition);
            components.add(new ComponentState(linePosition, 0, line.productId(), line.categoryId(),
                    ComponentType.BASE, line.productId(), line.baseTotalCentavos(), line.quantity(),
                    line.unitPriceCentavos(), false, bundled));
            for (int modifierPosition = 0; modifierPosition < line.modifiers().size(); modifierPosition++) {
                PricedModifier modifier = line.modifiers().get(modifierPosition);
                long amount = Math.multiplyExact(modifier.priceDeltaCentavos(), (long) line.quantity());
                components.add(new ComponentState(linePosition, modifierPosition + 1, line.productId(),
                        line.categoryId(), ComponentType.MODIFIER, modifier.optionId(), amount, line.quantity(),
                        modifier.priceDeltaCentavos(), false, bundled));
            }
        }
        return components;
    }

    private static PromotionEvaluation evaluation(long cartGross, Path path, CodeOutcome codeOutcome) {
        long gross = Math.addExact(cartGross, path.rewardGrossCentavos());
        return new PromotionEvaluation(gross, path.discountCentavos(), gross - path.discountCentavos(),
                path.appliedPromotions(), path.adjustments(), codeOutcome, path.rewardLines());
    }

    /**
     * One candidate outcome: what the promotions take off, what reward items they add, and the record of both.
     *
     * @param rewardGrossCentavos the catalog gross of the reward lines, which the order also carries
     */
    private record Path(long discountCentavos, long rewardGrossCentavos,
            List<AppliedPromotion> appliedPromotions, List<ComponentAdjustment> adjustments,
            List<RewardLine> rewardLines) {

        private Path {
            appliedPromotions = List.copyOf(appliedPromotions);
            adjustments = List.copyOf(adjustments);
            rewardLines = List.copyOf(rewardLines);
        }

        /** What this path does to the amount due: negative is a saving. */
        private long payableEffectCentavos() {
            return rewardGrossCentavos - discountCentavos;
        }
    }

    /** One payable unit of a base component, addressed by the component and its index within it. */
    private record Unit(ComponentState component, int unitIndex) {

        private UUID productId() {
            return component.productId;
        }

        private long unitPriceCentavos() {
            return component.unitAmountCentavos;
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
        private final int quantity;
        private final long unitAmountCentavos;
        private final boolean rewardGenerated;
        /** The stacking policy of the bundle that already priced this component, or null when none did. */
        private final StackingPolicy bundleStacking;
        private long remainingCentavos;

        private ComponentState(int linePosition, int componentPosition, UUID productId, UUID categoryId,
                ComponentType type, UUID componentId, long remainingCentavos, int quantity,
                long unitAmountCentavos, boolean rewardGenerated, StackingPolicy bundleStacking) {
            this.bundleStacking = bundleStacking;
            this.linePosition = linePosition;
            this.componentPosition = componentPosition;
            this.productId = productId;
            this.categoryId = categoryId;
            this.type = type;
            this.componentId = componentId;
            this.remainingCentavos = remainingCentavos;
            this.quantity = quantity;
            this.unitAmountCentavos = unitAmountCentavos;
            this.rewardGenerated = rewardGenerated;
        }

        private ComponentState copy() {
            return new ComponentState(linePosition, componentPosition, productId, categoryId, type, componentId,
                    remainingCentavos, quantity, unitAmountCentavos, rewardGenerated, bundleStacking);
        }
    }
}
