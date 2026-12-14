package ph.quickdish.api.payment;

import ph.quickdish.api.ordering.OrderActionReason;

/**
 * The one rule both money requests apply to the staff member's own note: trimmed, printable, at most 280
 * characters, and required for the reason that explains nothing by itself. A refusal names the field and never
 * echoes the value.
 */
final class RefundNotes {

    static final int NOTE_MAX = 280;

    private RefundNotes() {
    }

    /** @return the trimmed note, or null when there is none to keep */
    static String validated(String note, OrderActionReason reasonCode) {
        String trimmed = note == null ? null : note.strip();
        if (trimmed != null && trimmed.isEmpty()) {
            trimmed = null;
        }
        if (trimmed == null) {
            if (reasonCode == OrderActionReason.OTHER) {
                throw RefundRules.invalid("note is required when reasonCode is OTHER.");
            }
            return null;
        }
        if (trimmed.length() > NOTE_MAX) {
            throw RefundRules.invalid("note must be at most " + NOTE_MAX + " characters.");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw RefundRules.invalid("note must not contain control characters.");
        }
        return trimmed;
    }
}
