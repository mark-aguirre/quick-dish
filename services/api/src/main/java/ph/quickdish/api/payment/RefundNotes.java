package ph.quickdish.api.payment;

import java.util.regex.Pattern;
import ph.quickdish.api.ordering.OrderActionReason;

/**
 * The one rule both money requests apply to the staff member's own note: trimmed, printable, at most 280
 * characters, and required for the reason that explains nothing by itself. A refusal names the field and never
 * echoes the value.
 */
final class RefundNotes {

    static final int NOTE_MAX = 280;

    /** 32 random bytes as unpadded Base64url: the shape every credential in this product has. */
    private static final Pattern OVERRIDE_TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    private RefundNotes() {
    }

    /**
     * The manager's approval token a request may carry, checked for shape before any lookup so a body of the wrong
     * length is a {@code 400} rather than a database read. The value is a credential: a refusal says what the
     * field must look like and never echoes it.
     *
     * @return the token, or null when the request carried none
     */
    static String validatedOverrideToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        if (!OVERRIDE_TOKEN.matcher(token).matches()) {
            throw RefundRules.invalid("managerOverrideToken must be 43 URL-safe Base64 characters.");
        }
        return token;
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
