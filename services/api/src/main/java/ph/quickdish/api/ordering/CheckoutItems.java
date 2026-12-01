package ph.quickdish.api.ordering;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * What a customer asks to order: products, quantities, notes and chosen option ids, and nothing else. There is no
 * price, total or name here on purpose; every amount is decided by the server from the catalog.
 *
 * <p>The constructors check what can be checked without the catalog (quantity 1-99, note 0-500 characters, 1-50
 * lines, an option chosen once per line), so a value that exists is already well formed and normalised.
 */
public record CheckoutItems(List<Line> lines) {

    public CheckoutItems {
        if (lines == null || lines.isEmpty() || lines.size() > OrderRules.MAX_LINES) {
            throw OrderRules.invalid("An order needs between 1 and %d items.".formatted(OrderRules.MAX_LINES));
        }
        if (lines.stream().anyMatch(Objects::isNull)) {
            throw OrderRules.invalid("Every item needs a product.");
        }
        lines = List.copyOf(lines);
    }

    /**
     * The same order with extra server-decided lines appended, such as the items of a bundle the diner filled.
     * The appended lines keep their positions after every line the customer chose, and the whole order still has
     * to fit the per-order line limit.
     */
    public CheckoutItems plus(List<Line> extraLines) {
        if (extraLines.isEmpty()) {
            return this;
        }
        List<Line> combined = new ArrayList<>(lines);
        combined.addAll(extraLines);
        return new CheckoutItems(combined);
    }

    /**
     * One line of the order.
     *
     * @param productId the product
     * @param quantity 1 to 99
     * @param note optional free text for the kitchen; trimmed, never null (empty when absent)
     * @param optionIds the chosen modifier options, each at most once; never null
     */
    public record Line(UUID productId, int quantity, String note, List<UUID> optionIds) {

        public Line {
            if (productId == null) {
                throw OrderRules.invalid("Every item needs a product.");
            }
            if (quantity < OrderRules.MIN_QUANTITY || quantity > OrderRules.MAX_QUANTITY) {
                throw OrderRules.invalid("quantity must be between %d and %d."
                        .formatted(OrderRules.MIN_QUANTITY, OrderRules.MAX_QUANTITY));
            }
            note = normalizeNote(note);
            optionIds = checkedOptions(optionIds);
        }

        private static String normalizeNote(String raw) {
            String text = raw == null ? "" : raw.strip();
            if (text.codePointCount(0, text.length()) > OrderRules.NOTE_MAX) {
                throw OrderRules.invalid("note must be at most %d characters.".formatted(OrderRules.NOTE_MAX));
            }
            if (text.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n')) {
                throw OrderRules.invalid("note must not contain control characters.");
            }
            return text;
        }

        private static List<UUID> checkedOptions(List<UUID> raw) {
            if (raw == null) {
                return List.of();
            }
            if (raw.size() > OrderRules.MAX_OPTIONS_PER_LINE) {
                throw OrderRules.invalid("An item can have at most %d options."
                        .formatted(OrderRules.MAX_OPTIONS_PER_LINE));
            }
            Set<UUID> seen = new HashSet<>();
            for (UUID id : raw) {
                if (id == null) {
                    throw OrderRules.invalid("Every option needs an id.");
                }
                if (!seen.add(id)) {
                    throw OrderRules.invalid("Each option can be chosen only once per item.");
                }
            }
            return List.copyOf(raw);
        }
    }
}
