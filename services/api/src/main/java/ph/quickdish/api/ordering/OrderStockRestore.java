package ph.quickdish.api.ordering;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.catalog.ProductStockService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.payment.RefundLineQuery;

/**
 * Puts a tracked product's units back when an order stops being food the kitchen will make. One rule decides it,
 * and it is deliberately narrow:
 *
 * <p><b>Stock goes back only for units that left the ticket.</b> A cancelled order, a closed-unpaid order and the
 * lines a staff member removed from a paid order are all units nobody will cook, so their stock is available to the
 * next diner. A refund by amount puts nothing back, because the diner keeps the food: the money moved and the
 * kitchen did not. The same reasoning covers a full refund of an order that is still being prepared — the units are
 * only released by the cancel that goes with it, never by the money leg on its own.
 *
 * <p><b>A failed refund does not take the units back off again.</b> The units of every refund, failed ones
 * included, are what {@link RefundLineQuery#cancelledQuantities} counts, and that is the right number here for the
 * same reason the kitchen uses it: the cook stopped making those units the moment the ticket changed, and a
 * provider timeout does not put them back on the pan.
 *
 * <p>Both methods must run inside the caller's transaction, which {@link Propagation#MANDATORY} enforces, so a
 * restore commits with the cancel or refund that caused it or not at all. Once-only is a property of the callers,
 * not of a counter kept here: {@link OrderAmendment#cancel} only runs on a cancellable order and
 * {@link OrderPaymentRelease#failPayment} only on one still awaiting payment, so each of those restores a given
 * order's remaining units exactly once; a line refund's units are the lines of one refund row, which is written
 * once.
 */
@Service
class OrderStockRestore {

    private final OrderItemRepository items;
    private final RefundLineQuery refundLines;
    private final ProductStockService stock;

    OrderStockRestore(OrderItemRepository items, RefundLineQuery refundLines, ProductStockService stock) {
        this.items = items;
        this.refundLines = refundLines;
        this.stock = stock;
    }

    /**
     * Puts back every unit still on the order's ticket: what was ordered, less what earlier refunds already took
     * off. Called when the whole order stops, so nothing of it will be prepared.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void restoreRemaining(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        stock.restore(tenant, unitsStillOnTheTicket(ticket(tenant, orderId),
                refundLines.cancelledQuantities(tenant, orderId)));
    }

    /**
     * Puts back the units one line refund has just taken off the ticket.
     *
     * @param voided the refund's own lines; a line the order does not have is ignored rather than refused, because
     *        the refund that wrote it has already been accepted and its own validation is what bounds it
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void restoreVoidedUnits(TenantId tenant, UUID orderId, List<OrderAmendment.VoidedUnits> voided) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(voided, "voided");
        if (voided.isEmpty()) {
            return;
        }
        stock.restore(tenant, unitsOfVoidedLines(ticket(tenant, orderId), voided));
    }

    /** One line of an order as the restore rule sees it: whose stock it moves, and how many units it ordered. */
    record TicketLine(UUID orderItemId, UUID productId, int quantity) {
    }

    /**
     * The units of each product still on the ticket: what each line ordered, less what refunds already took off it.
     * A line whose units are all gone contributes nothing, and several lines of one product add up, which is how a
     * bundle's component item and the diner's own line of the same dish come back together.
     *
     * @param alreadyOff units refunds have taken off each line, by order line id; a line that is absent is whole
     */
    static Map<UUID, Integer> unitsStillOnTheTicket(List<TicketLine> lines, Map<UUID, Integer> alreadyOff) {
        Map<UUID, Integer> unitsByProduct = new HashMap<>();
        for (TicketLine line : lines) {
            int remaining = line.quantity() - alreadyOff.getOrDefault(line.orderItemId(), 0);
            if (remaining > 0) {
                unitsByProduct.merge(line.productId(), remaining, Integer::sum);
            }
        }
        return unitsByProduct;
    }

    /**
     * The units of each product one refund took off, read through the order's own lines. A refund line naming
     * something this order does not have contributes nothing rather than failing: the refund it belongs to has
     * already been accepted, and its own validation is what bounds it.
     */
    static Map<UUID, Integer> unitsOfVoidedLines(List<TicketLine> lines, List<OrderAmendment.VoidedUnits> voided) {
        Map<UUID, UUID> productOfLine = new HashMap<>();
        lines.forEach(line -> productOfLine.put(line.orderItemId(), line.productId()));
        Map<UUID, Integer> unitsByProduct = new HashMap<>();
        for (OrderAmendment.VoidedUnits line : voided) {
            UUID productId = productOfLine.get(line.orderItemId());
            if (productId != null && line.quantity() > 0) {
                unitsByProduct.merge(productId, line.quantity(), Integer::sum);
            }
        }
        return unitsByProduct;
    }

    private List<TicketLine> ticket(TenantId tenant, UUID orderId) {
        return items.findByRestaurantIdAndOrderIdOrderByPositionAsc(tenant.value(), orderId).stream()
                .map(item -> new TicketLine(item.getId(), item.getProductId(), item.getQuantity()))
                .toList();
    }
}
