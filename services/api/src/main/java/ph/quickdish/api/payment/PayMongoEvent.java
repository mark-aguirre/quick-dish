package ph.quickdish.api.payment;

import java.util.Optional;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The few fields of a PayMongo webhook that this service reads, taken from the documented shape
 * ({@code data.id}, {@code data.attributes.type}, {@code livemode}, and the checkout session under
 * {@code data.attributes.data}). A refund event carries a refund there instead of a session, either as the resource
 * itself or in the resource's {@code refunds} array. Nothing else of the payload is kept: it also holds customer
 * details this service has no use for.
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
 * @param refundId the refund's id ({@code ref_...}), or null
 * @param refundStatus the provider's own refund status, one of the four it documents, or null. The waiting value
 *        {@code processing} is in the allowlist on purpose: it is where a claim-link refund sits for up to three
 *        days, so dropping it would store no status and settle the commonest such event as a malformed one
 * @param refundAmountCentavos the refund's amount in centavos, or null when absent or not a positive integer
 * @param refundPaymentId the id of the payment the refund belongs to ({@code pay_...}), or null
 */
record PayMongoEvent(String eventId, String type, Boolean livemode, String sessionId, String reference,
        Long amountCentavos, String currency, String providerPaymentId, String paymentMethod, String refundId,
        String refundStatus, Long refundAmountCentavos, String refundPaymentId) {

    static final String PAID_TYPE = "checkout_session.payment.paid";
    static final String REFUNDED_TYPE = "payment.refunded";
    static final String REFUND_UPDATED_TYPE = "payment.refund.updated";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern EVENT_ID = Pattern.compile("evt_[A-Za-z0-9_]{8,100}");
    private static final Pattern SESSION_ID = Pattern.compile("cs_[A-Za-z0-9_]{8,100}");
    private static final Pattern PAYMENT_ID = Pattern.compile("pay_[A-Za-z0-9_]{8,100}");
    private static final Pattern REFUND_ID = Pattern.compile("(rf|ref)_[A-Za-z0-9_]{8,100}");
    private static final Pattern REFUND_STATUS = Pattern.compile("pending|processing|succeeded|failed");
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

    /**
     * The payment a refund in an <em>unverified</em> body claims to belong to; used only to locate the restaurant's
     * secret, exactly like {@link #sessionIdOf}, because a refund event names no checkout session.
     */
    static Optional<String> refundPaymentIdOf(JsonNode root) {
        JsonNode resource = root.path("data").path("attributes").path("data");
        return text(refundResource(resource).path("attributes").path("payment_id"), PAYMENT_ID)
                .or(() -> text(resource.path("id"), PAYMENT_ID));
    }

    /** The refund an <em>unverified</em> body names, as a second try for a refund this service already knows. */
    static Optional<String> refundIdOf(JsonNode root) {
        return text(refundResource(root.path("data").path("attributes").path("data")).path("id"), REFUND_ID);
    }

    /** Extracts the fields; call only after the signature has been verified. */
    static PayMongoEvent from(JsonNode root) {
        JsonNode data = root.path("data");
        JsonNode attributes = data.path("attributes");
        JsonNode session = attributes.path("data");
        JsonNode paid = paidPayment(session.path("attributes").path("payments"));
        JsonNode refund = refundResource(session);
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
                text(paid.path("attributes").path("source").path("type"), PAYMENT_METHOD).orElse(null),
                text(refund.path("id"), REFUND_ID).orElse(null),
                text(refund.path("attributes").path("status"), REFUND_STATUS).orElse(null),
                amount(refund.path("attributes").path("amount")),
                text(refund.path("attributes").path("payment_id"), PAYMENT_ID)
                        .or(() -> text(session.path("id"), PAYMENT_ID)).orElse(null));
    }

    /**
     * The refund a refund event is about: the event's own resource when that is a refund, and otherwise the newest
     * entry of the resource's {@code refunds} array, which is how an event about the <em>payment</em> carries it.
     * Missing node when the body names no refund at all.
     */
    private static JsonNode refundResource(JsonNode resource) {
        if (text(resource.path("id"), REFUND_ID).isPresent()) {
            return resource;
        }
        JsonNode refunds = resource.path("attributes").path("refunds");
        if (refunds.isArray()) {
            for (int index = refunds.size() - 1; index >= 0; index--) {
                JsonNode refund = refunds.get(index);
                if (refund.isObject() && text(refund.path("id"), REFUND_ID).isPresent()) {
                    return refund;
                }
            }
        }
        return resource.path("none");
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
