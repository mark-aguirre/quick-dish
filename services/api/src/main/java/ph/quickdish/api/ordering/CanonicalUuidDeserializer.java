package ph.quickdish.api.ordering;

import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/**
 * Reads a UUID only in its canonical text form: 36 characters, lowercase hex, hyphens after 8, 12, 16 and 20 digits.
 * Jackson's own UUID reader (and {@link UUID#fromString}) also accept uppercase, missing leading zeros
 * ({@code 1-1-1-1-1}) and, for other lengths, Base64. An idempotency key must have exactly one spelling, so those
 * forms are refused. Only a JSON string is accepted: numbers, booleans, arrays and objects are not coerced.
 */
public final class CanonicalUuidDeserializer extends ValueDeserializer<UUID> {
    private static final Pattern CANONICAL =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    /** Required by Jackson to instantiate the deserializer named in {@code @JsonDeserialize(using = ...)}. */
    public CanonicalUuidDeserializer() {
    }

    /** The one parse used by the JSON reader; {@code null} means the text is not a canonical UUID. */
    static UUID parseOrNull(String text) {
        if (text == null || !CANONICAL.matcher(text).matches()) {
            return null;
        }
        return UUID.fromString(text);
    }

    @Override
    public UUID deserialize(JsonParser parser, DeserializationContext context) {
        if (!parser.hasToken(JsonToken.VALUE_STRING)) {
            return (UUID) context.handleUnexpectedToken(UUID.class, parser);
        }
        String text = parser.getString();
        UUID parsed = parseOrNull(text);
        if (parsed == null) {
            throw context.weirdStringException(text, UUID.class,
                    "must be a UUID in lowercase canonical form (8-4-4-4-12 hexadecimal digits)");
        }
        return parsed;
    }
}
