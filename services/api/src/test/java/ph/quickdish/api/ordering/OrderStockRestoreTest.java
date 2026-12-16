package ph.quickdish.api.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.ordering.OrderAmendment.VoidedUnits;
import ph.quickdish.api.ordering.OrderStockRestore.TicketLine;

/**
 * The restore rule itself: stock goes back only for units that left the ticket, counted once. Both halves are pure
 * functions, so this needs no database and no order.
 */
class OrderStockRestoreTest {

    private static final UUID SISIG = UUID.randomUUID();
    private static final UUID ADOBO = UUID.randomUUID();
    private static final UUID SISIG_LINE = UUID.randomUUID();
    private static final UUID ADOBO_LINE = UUID.randomUUID();
    private static final UUID BUNDLE_SISIG_LINE = UUID.randomUUID();

    @Test
    void onlyUnitsThatLeftTheTicketGoBackAndEachOnlyOnce() {
        List<TicketLine> ticket = List.of(
                new TicketLine(SISIG_LINE, SISIG, 3),
                new TicketLine(ADOBO_LINE, ADOBO, 2),
                // A bundle's component item is an ordinary extra line of the same dish, so the two add up.
                new TicketLine(BUNDLE_SISIG_LINE, SISIG, 1));

        // A cancel with nothing refunded before it: everything the diner ordered comes back.
        assertThat(OrderStockRestore.unitsStillOnTheTicket(ticket, Map.of()))
                .containsExactlyInAnyOrderEntriesOf(Map.of(SISIG, 4, ADOBO, 2));

        // A cancel after a line refund already removed two sisig and the whole adobo line: only what is still to be
        // cooked goes back, so the units the earlier refund restored are not counted a second time.
        assertThat(OrderStockRestore.unitsStillOnTheTicket(ticket, Map.of(SISIG_LINE, 2, ADOBO_LINE, 2)))
                .as("a line with nothing left on it contributes nothing")
                .containsExactlyInAnyOrderEntriesOf(Map.of(SISIG, 2));

        // The line refund itself restores exactly the units it took off, read through the order's own lines.
        assertThat(OrderStockRestore.unitsOfVoidedLines(ticket,
                List.of(new VoidedUnits(SISIG_LINE, 2), new VoidedUnits(ADOBO_LINE, 2))))
                .containsExactlyInAnyOrderEntriesOf(Map.of(SISIG, 2, ADOBO, 2));

        // A refund by amount names no lines, so the diner keeps the food and nothing goes back.
        assertThat(OrderStockRestore.unitsOfVoidedLines(ticket, List.of())).isEmpty();

        // A line this order does not have is ignored rather than invented.
        assertThat(OrderStockRestore.unitsOfVoidedLines(ticket, List.of(new VoidedUnits(UUID.randomUUID(), 5))))
                .isEmpty();
    }
}
