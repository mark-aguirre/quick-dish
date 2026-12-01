package ph.quickdish.api.ordering;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.CatalogPricingService;
import ph.quickdish.api.catalog.OrderableProduct;
import ph.quickdish.api.catalog.OrderableProduct.OrderableGroup;
import ph.quickdish.api.catalog.OrderableProduct.OrderableOption;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.ordering.PricedOrder.PricedModifier;

/**
 * Turns what a customer asked for into what they will be charged. The customer names products, quantities and option
 * ids; every name and amount comes from the catalog read in the caller's transaction, for the restaurant of the
 * resolved table only. There is no way to supply a price.
 *
 * <p>A product or option the catalog does not currently offer to this restaurant (unknown, deleted, switched off,
 * or another restaurant's) is refused with one indistinguishable {@code 409}. A product's choices must satisfy each of
 * its groups: at least {@code minSelections}, and at most the smaller of {@code maxSelections} and the number of
 * options currently offered, otherwise {@code 400}. Amounts are exact {@code long} centavos; arithmetic that would
 * overflow is refused rather than wrapped.
 */
@Service
public class OrderPricingService {

    private final CatalogPricingService catalog;

    OrderPricingService(CatalogPricingService catalog) {
        this.catalog = catalog;
    }

    /**
     * @param table the table the scene token resolved to; its restaurant is the only one whose catalog is read
     * @param items what the customer asked for
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 409} when the menu no longer matches the
     *         order, {@code 400} when a group's selection limits are not met
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PricedOrder price(TableResolution table, CheckoutItems items) {
        Set<UUID> productIds = new LinkedHashSet<>();
        items.lines().forEach(line -> productIds.add(line.productId()));
        Map<UUID, OrderableProduct> products = catalog.orderableProducts(table.tenantId(), productIds);

        List<PricedLine> lines = new ArrayList<>();
        long total = 0;
        try {
            for (Line line : items.lines()) {
                OrderableProduct product = products.get(line.productId());
                if (product == null) {
                    throw OrderRules.menuChanged();
                }
                PricedLine priced = priceLine(product, line);
                lines.add(priced);
                total = Math.addExact(total, priced.lineTotalCentavos());
            }
        } catch (ArithmeticException tooLarge) {
            throw OrderRules.invalid("The order total is too large.");
        }
        return new PricedOrder(lines, total);
    }

    private static PricedLine priceLine(OrderableProduct product, Line line) {
        Map<UUID, UUID> groupOfOption = new HashMap<>();
        for (OrderableGroup group : product.groups()) {
            for (OrderableOption option : group.options()) {
                groupOfOption.put(option.id(), group.id());
            }
        }
        Map<UUID, Integer> chosenPerGroup = new HashMap<>();
        Set<UUID> chosen = new HashSet<>(line.optionIds());
        for (UUID optionId : line.optionIds()) {
            UUID groupId = groupOfOption.get(optionId);
            if (groupId == null) {
                throw OrderRules.menuChanged();
            }
            chosenPerGroup.merge(groupId, 1, Integer::sum);
        }

        List<PricedModifier> modifiers = new ArrayList<>();
        long unitTotal = product.priceCentavos();
        for (OrderableGroup group : product.groups()) {
            int count = chosenPerGroup.getOrDefault(group.id(), 0);
            int allowed = Math.min(group.maxSelections(), group.options().size());
            if (count < group.minSelections()) {
                throw OrderRules.invalid("Choose at least %d option(s) for %s.".formatted(group.minSelections(),
                        group.name()));
            }
            if (count > allowed) {
                throw OrderRules.invalid("Choose at most %d option(s) for %s.".formatted(allowed, group.name()));
            }
            for (OrderableOption option : group.options()) {
                if (chosen.contains(option.id())) {
                    modifiers.add(new PricedModifier(group.id(), group.name(), option.id(), option.name(),
                            option.priceDeltaCentavos()));
                    unitTotal = Math.addExact(unitTotal, option.priceDeltaCentavos());
                }
            }
        }
        long lineTotal = Math.multiplyExact(unitTotal, (long) line.quantity());
        return new PricedLine(product.id(), product.categoryId(), product.name(), product.priceCentavos(),
                product.taxTreatment(), product.statutoryDiscountEligible(), line.quantity(), line.note(), modifiers,
                lineTotal);
    }
}
