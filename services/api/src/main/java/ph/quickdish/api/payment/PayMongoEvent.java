package ph.quickdish.api.payment;

import java.util.Optional;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The few fields of a PayMongo webhook that this service reads, taken from the documented shape
 * ({@code data.id}, {@code data.attributes.type}, {@code livemode}, and the checkout session under
 * {@code data.attributes.data}). Nothing else of the payload is kept: it also holds customer details this service has
 * no use for.
 *
 * <p>Parsing is lenient about what is missing (a missing or unusable value becomes {@code null}) and strict about what
 * it keeps: ids and codes are accepted only in their documented formats, so whatever is stored fits the database's own
 * constraints. It never throws on hostile input.
 *
 * <p>{@link #sessionIdOf} reads the one field used <em>before</em> the signature is verified, only to find which
 * restaurant's secret to verify with. Everything else is read after verification.
 *
 * @param eventId PayMongo's event id ({@code evt_...}), or null
 * @param type the event type, for example {@code checkout_session.payment.paid}, or null
 * @param livemode the event's {@code livemode} flag, or null when absent or not a boolean
 * @param sessionId the checkout session id ({@code cs_...}), or null
 * @param reference the session's {@code reference_number} (our order number), or null
 * @param amountCentavos the amount of the paid payment in centavos, or null when absent or not a positive integer
 * @param currency the paid payment's three-letter currency, or null
 * @param providerPaymentId the paid payment's id ({@code pay_...}), or null
 * @param paymentMethod the allowlisted payment source type, or null
 */
record PayMongoEvent(String eventId, String type, Boolean livemode, String sessionId, String reference,
        Long amountCentavos, String currency, String providerPaymentId, String paymentMethod) {

    static final String PAID_TYPE = "checkout_session.payment.paid";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern EVENT_ID = Pattern.compile("evt_[A-Za-z0-9_]{8,100}");
    private static final Pattern SESSION_ID = Pattern.compile("cs_[A-Za-z0-9_]{8,100}");
    private static final Pattern PAYMENT_ID = Pattern.compile("pay_[A-Za-z0-9_]{8,100}");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final Pattern TYPE = Pattern.compile("[a-z][a-z0-9_.]{2,79}");
    private static final Pattern PAYMENT_METHOD = Pattern.compile("card|gcash|paymaya|qrph");
    private static final Pattern REFERENCE = Pattern.compile("[\\x21-\\x7E]{1,64}");

    /** Reads the body as JSON, or empty when it is not a JSON object. The body is not modified or retained. */
    static Optional<JsonNode> parse(byte[] body) {
        try {
            JsonNode root = JSON.readTree(body);
            return root != null && root.isObject() ? Optional.of(root) : Optional.empty();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** The checkout session id named by an unverified body; used only to locate the restaurant's secret. */
    static Optional<String> sessionIdOf(JsonNode root) {
        return text(root.path("data").path("attributes").path("data").path("id"), SESSION_ID);
    }

    /** Extracts the fields; call only after the signature has been verified. */
    static PayMongoEvent from(JsonNode root) {
        JsonNode data = root.path("data");
        JsonNode attributes = data.path("attributes");
        JsonNode session = attributes.path("data");
        JsonNode paid = paidPayment(session.path("attributes").path("payments"));
        JsonNode livemode = attributes.path("livemode");
        return new PayMongoEvent(
                text(data.path("id"), EVENT_ID).orElse(null),
                text(attributes.path("type"), TYPE).orElse(null),
                livemode.isBoolean() ? livemode.booleanValue() : null,
                text(session.path("id"), SESSION_ID).orElse(null),
                text(session.path("attributes").path("reference_number"), REFERENCE).orElse(null),
                amount(paid.path("attributes").path("amount")),
                text(paid.path("attributes").path("currency"), CURRENCY).orElse(null),
                text(paid.path("id"), PAYMENT_ID).orElse(null),
                text(paid.path("attributes").path("source").path("type"), PAYMENT_METHOD).orElse(null));
    }

    /** The payment entry with status {@code paid}; PayMongo documents at most one. Missing node when there is none. */
    private static JsonNode paidPayment(JsonNode payments) {
        if (payments.isArray()) {
            for (JsonNode payment : payments) {
                JsonNode status = payment.path("attributes").path("status");
                if (status.isString() && "paid".equals(status.asString())) {
                    return payment;
                }
            }
        }
        return payments.path("none");
    }

    private static Optional<String> text(JsonNode node, Pattern format) {
        if (node.isString() && format.matcher(node.asString()).matches()) {
            return Optional.of(node.asString());
        }
        return Optional.empty();
    }

    private static Long amount(JsonNode node) {
        if (node.isIntegralNumber() && node.canConvertToLong() && node.longValue() > 0) {
            return node.longValue();
        }
        return null;
    }
}
