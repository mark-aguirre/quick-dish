package ph.quickdish.api.payment;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.payment.CreateHostedCheckoutCommand.Line;
import ph.quickdish.api.payment.PaymentGatewayException.Kind;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;
import ph.quickdish.api.tenant.PaymentGatewayCredential;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Creates PayMongo Hosted Checkout sessions ({@code POST /v2/checkout_sessions}) with the restaurant's own secret
 * key. Each restaurant is its own PayMongo merchant, so the key is looked up per call for the command's restaurant and
 * sent as the HTTP Basic username with an empty password; nothing is cached and no key is shared.
 *
 * <p>The request carries integer centavo line items, the order number as {@code reference_number}, the order and
 * restaurant ids as metadata, the success and cancel URLs, and {@code pass_on_fees=false} and
 * {@code send_email_receipt=false}. The methods offered are exactly the ones the restaurant enabled. Every call for one
 * order sends the same {@code Idempotency-Key} ({@code quickdish:checkout:{orderId}}), so a retry after a timeout
 * returns the session the first call created.
 *
 * <p>An unpaid session is closed through {@code POST /v2/checkout_sessions/{id}/expire} with the same credential and
 * its own idempotency key. Only a successful answer whose session status is neither payable nor paid is reported as
 * {@link HostedCheckoutExpiry#EXPIRED}; every other answer leaves the session treated as live, so nothing the order
 * holds is given up on a guess.
 *
 * <p>Failures are classified for the caller: timeouts, network errors, 408, 409, 429, 5xx and unreadable success
 * bodies are {@link Kind#RETRYABLE} (a session may or may not exist; repeating is safe because of the idempotency key);
 * other non-success answers and unsafe answers are {@link Kind#REJECTED}. Redirects are never followed, so the key
 * cannot be forwarded to another host. The response body is read (capped) only to extract the session, and neither it
 * nor the key is ever logged or put in an exception.
 *
 * <p>Refunds reuse all of that. A refund is created at {@code quickdish.payment.paymongo.refund-url} (or, for the one
 * rail the provider documents on its own host, {@code qrph-refund-url}) with {@code Idempotency-Key:
 * quickdish:refund:{refundId}}, the restaurant's own order number as the provider's note and our refund id as
 * {@code metadata.quickdish_refund_id}, which is the exact key the safety net matches a listing on. The refunds of one
 * payment are listed with {@code GET} against the same collection, which moves no money and is therefore the only safe
 * way to find out whether a refund whose answer was lost exists. Refund failures are classified by the provider's own
 * error code in both of the vocabularies it publishes; an answer that cannot be classified, or cannot be read, stays
 * retryable, so a refund is never recorded as failed when it may have succeeded.
 */
@Component
@ConditionalOnProperty(name = "quickdish.payment.gateway", havingValue = "paymongo", matchIfMissing = true)
final class PayMongoGateway implements PaymentGateway {

    static final String PROVIDER = "PAYMONGO";
    static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    private static final Logger LOG = LoggerFactory.getLogger(PayMongoGateway.class);
    private static final String CHECKOUT_SESSIONS_PATH = "/v2/checkout_sessions";
    private static final String CURRENCY = "PHP";
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int MAX_DESCRIPTION_LENGTH = 250;
    private static final int MAX_NOTE_LENGTH = 255;
    private static final String QRPH_METHOD = "qrph";
    /** The metadata key that names our own refund row; a {@code PYM_} prefix would be reserved and stripped. */
    private static final String REFUND_METADATA_KEY = "quickdish_refund_id";
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(408, 409, 425, 429);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Every refund error PayMongo documents, in both of the vocabularies it publishes: the reference's fourteen
     * codes, and the three alternative names the refunds guide gives three of the same failures. Everything else is
     * retryable, so the safety net reads the payment's refunds before anything is recorded as a failure.
     */
    private static final Map<String, Classification> REFUND_FAILURES = Map.ofEntries(
            Map.entry("provider_processing_error", Classification.retryable("PROVIDER_PROCESSING_ERROR")),
            Map.entry("resource_processing_error", Classification.retryable("RESOURCE_PROCESSING_ERROR")),
            Map.entry("resource_processing_state", Classification.rejected("PROVIDER_REFUND_IN_FLIGHT")),
            Map.entry("resource_pending_state", Classification.rejected("PROVIDER_REFUND_IN_FLIGHT")),
            Map.entry("available_balance_insufficient", Classification.rejected("BALANCE_INSUFFICIENT")),
            Map.entry("allowed_date_exceeded", Classification.rejected("WINDOW_CLOSED")),
            Map.entry("parameter_above_maximum", Classification.rejected("AMOUNT_NOT_ALLOWED")),
            Map.entry("payment_method_not_allowed", Classification.rejected("METHOD_NEEDS_PAYMONGO")),
            Map.entry("resource_disputed_state", Classification.rejected("PAYMENT_DISPUTED")),
            Map.entry("resource_failed_state", Classification.rejected("PAYMENT_NOT_PAID")),
            Map.entry("resource_not_found", Classification.loud("PAYMENT_UNKNOWN")),
            Map.entry("livemode_mismatched", Classification.loud("ENVIRONMENT_MISMATCH")),
            Map.entry("parameter_invalid", Classification.rejected("METHOD_NOT_REFUNDABLE")),
            Map.entry("refund_not_allowed", Classification.rejected("METHOD_NOT_REFUNDABLE")),
            // The refunds guide's own names for three of the failures above.
            Map.entry("payment_not_found", Classification.loud("PAYMENT_UNKNOWN")),
            Map.entry("refund_amount_exceeds_payment", Classification.rejected("AMOUNT_NOT_ALLOWED")),
            Map.entry("payment_not_refundable", Classification.rejected("PAYMENT_NOT_PAID")));

    private final PaymentCredentialService credentials;
    private final RestClient client;
    private final String refundUrl;
    private final String qrphRefundUrl;

    PayMongoGateway(PaymentCredentialService credentials, PaymentProperties properties) {
        this.credentials = Objects.requireNonNull(credentials, "credentials");
        PaymentProperties.PayMongo settings = properties.paymongo();
        this.refundUrl = settings.refundUrl();
        this.qrphRefundUrl = settings.qrphRefundUrl();
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(settings.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(settings.readTimeout());
        this.client = RestClient.builder().baseUrl(settings.baseUrl()).requestFactory(factory).build();
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public HostedCheckoutSession createHostedCheckout(CreateHostedCheckoutCommand command) {
        PaymentGatewayCredential credential = credentials
                .findForCheckout(command.tenantId().value(), command.environment())
                .orElseThrow(() -> failure(Kind.REJECTED, "NO_CREDENTIALS",
                        "The restaurant has no payment credentials for this environment", command));
        Answer answer = send(command, credential);
        HostedCheckoutSession session = interpret(answer, command);
        LOG.info("Hosted checkout created orderNumber={} providerSessionId={} methods={}", command.orderNumber(),
                session.providerSessionId(), credential.enabledMethods());
        return session;
    }

    @Override
    public HostedCheckoutExpiry expireHostedCheckout(ExpireHostedCheckoutCommand command) {
        PaymentGatewayCredential credential = credentials
                .findForCheckout(command.tenantId().value(), command.environment())
                .orElseThrow(() -> expiryFailure(Kind.REJECTED, "NO_CREDENTIALS",
                        "The restaurant has no payment credentials for this environment", command));
        Answer answer = sendExpire(command, credential);
        HostedCheckoutExpiry expiry = interpretExpiry(answer, command);
        LOG.info("Hosted checkout expiry requested providerSessionId={} outcome={}", command.providerSessionId(),
                expiry);
        return expiry;
    }

    @Override
    public ProviderRefund createRefund(CreateRefundCommand command) {
        PaymentGatewayCredential credential = credentials
                .findForCheckout(command.tenant().value(), command.environment())
                .orElseThrow(() -> refundFailure(Kind.REJECTED, "NO_CREDENTIALS",
                        "The restaurant has no payment credentials for this environment", command.refundId()));
        byte[] body = JSON.writeValueAsBytes(refundBody(command));
        URI uri = URI.create(refundCollection(command.paymentMethod()));
        Answer answer;
        try {
            answer = client.post()
                    .uri(uri)
                    .header(HttpHeaders.AUTHORIZATION, basic(credential))
                    // Only a creation carries it: a repeat under the same key returns the original refund.
                    .header(IDEMPOTENCY_HEADER, command.idempotencyKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)
                    .exchange((request, response) ->
                            new Answer(response.getStatusCode().value(), readCapped(response.getBody())));
        } catch (RestClientException e) {
            boolean timeout = causedByTimeout(e);
            throw refundFailure(Kind.RETRYABLE, timeout ? "TIMEOUT" : "IO_ERROR",
                    timeout ? "PayMongo did not answer in time" : "PayMongo could not be reached",
                    command.refundId());
        }
        int status = answer.status();
        if (status < 200 || status >= 300) {
            throw refused(answer, command);
        }
        ProviderRefund refund = readRefund(answer.body(), command.amountCentavos(), command.refundId()).refund();
        LOG.info("Refund sent refundId={} status={}", command.refundId(), refund.status());
        return refund;
    }

    @Override
    public RefundListing listRefunds(ListRefundsCommand command) {
        PaymentGatewayCredential credential = credentials
                .findForCheckout(command.tenant().value(), command.environment())
                .orElseThrow(() -> refundFailure(Kind.REJECTED, "NO_CREDENTIALS",
                        "The restaurant has no payment credentials for this environment", null));
        Answer answer = get(listingUri(command), credential, null);
        JsonNode root;
        try {
            root = JSON.readTree(answer.body());
        } catch (tools.jackson.core.JacksonException e) {
            throw refundFailure(Kind.RETRYABLE, "UNSAFE_RESPONSE", "PayMongo's answer could not be read", null);
        }
        JsonNode data = root.path("data");
        if (!data.isArray()) {
            throw refundFailure(Kind.RETRYABLE, "UNSAFE_RESPONSE", "PayMongo's answer could not be read", null);
        }
        List<RefundListing.Entry> entries = new ArrayList<>();
        for (JsonNode listed : data) {
            // One unreadable entry fails the whole listing: a refund missed here would be sent a second time.
            entries.add(entry(listed, null, null));
        }
        JsonNode hasMore = root.path("has_more");
        return new RefundListing(entries, hasMore.isBoolean() && hasMore.booleanValue());
    }

    /**
     * One refund as the provider now holds it. The port has no retrieve (the safety net reads the whole payment,
     * which is the only answer that can prove a refund is absent), so this serves a targeted check of one refund.
     */
    ProviderRefund retrieveRefund(TenantId tenant, PaymentEnvironment environment, String providerRefundId,
            String paymentMethod) {
        PaymentGatewayCredential credential = credentials.findForCheckout(tenant.value(), environment)
                .orElseThrow(() -> refundFailure(Kind.REJECTED, "NO_CREDENTIALS",
                        "The restaurant has no payment credentials for this environment", null));
        URI uri = URI.create(refundCollection(paymentMethod) + "/" + encode(providerRefundId));
        return readRefund(get(uri, credential, null).body(), null, null).refund();
    }

    /**
     * A {@code GET} on a refund resource: no idempotency key, because the provider honours one on creation only,
     * and no decision from anything but a success, because a read that was refused proves nothing either way.
     */
    private Answer get(URI uri, PaymentGatewayCredential credential, UUID refundId) {
        Answer answer;
        try {
            answer = client.get()
                    .uri(uri)
                    .header(HttpHeaders.AUTHORIZATION, basic(credential))
                    .accept(MediaType.APPLICATION_JSON)
                    .exchange((request, response) ->
                            new Answer(response.getStatusCode().value(), readCapped(response.getBody())));
        } catch (RestClientException e) {
            boolean timeout = causedByTimeout(e);
            throw refundFailure(Kind.RETRYABLE, timeout ? "TIMEOUT" : "IO_ERROR",
                    timeout ? "PayMongo did not answer in time" : "PayMongo could not be reached", refundId);
        }
        int status = answer.status();
        if (status >= 200 && status < 300) {
            return answer;
        }
        String code = "HTTP_" + status;
        if (status >= 500 || RETRYABLE_STATUSES.contains(status)) {
            throw refundFailure(Kind.RETRYABLE, code,
                    "PayMongo is temporarily unavailable (status %d)".formatted(status), refundId);
        }
        // A read that is refused decides nothing: every caller must leave the refunds it asked about alone.
        throw refundFailure(Kind.RETRYABLE, "UNSAFE_RESPONSE",
                "PayMongo did not answer the refund listing (status %d)".formatted(status), refundId);
    }

    /**
     * {@code GET} the refunds collection with the documented, dotted query parameters of one payment. The listing
     * is always the ordinary collection: the provider documents a host of its own for <em>creating</em> one rail's
     * refunds, and the listing of a payment's refunds on the API server.
     */
    private URI listingUri(ListRefundsCommand command) {
        StringBuilder url = new StringBuilder(refundUrl)
                .append("?data.attributes.payment_id=").append(encode(command.providerPaymentId()))
                .append("&data.attributes.limit=").append(command.limit());
        if (command.after() != null && !command.after().isBlank()) {
            url.append("&data.attributes.after=").append(encode(command.after()));
        }
        return URI.create(url.toString());
    }

    /** The refunds collection to use: one rail is documented on a host of its own. */
    private String refundCollection(String paymentMethod) {
        return QRPH_METHOD.equalsIgnoreCase(paymentMethod) ? qrphRefundUrl : refundUrl;
    }

    /** The documented request body: the amount, the payment, our mapped reason, and the two matching fields. */
    private static Map<String, Object> refundBody(CreateRefundCommand command) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("amount", command.amountCentavos());
        attributes.put("payment_id", command.providerPaymentId());
        attributes.put("reason", command.providerReason());
        // The restaurant's own order number, so it can match the refund in its own dashboard. No staff note.
        attributes.put("notes", truncateNote("QuickDish order #" + command.orderNumber()));
        // Never a PYM_ key: the provider reserves and strips those, and this is the safety net's exact key.
        attributes.put("metadata", Map.of(REFUND_METADATA_KEY, command.refundId().toString()));
        return Map.of("data", Map.of("attributes", attributes));
    }

    /**
     * What the provider said about one refund, with everything this product cannot make sense of refused: the id's
     * shape, a positive amount that is the one asked for, the currency, one of the four documented statuses and a
     * safe claim link. A refusal is retryable, so the refund row stays requested for the safety net rather than
     * being written as a success.
     */
    private RefundListing.Entry readRefund(byte[] body, Long expectedAmount, UUID refundId) {
        JsonNode data;
        try {
            data = JSON.readTree(body).path("data");
        } catch (tools.jackson.core.JacksonException e) {
            throw refundFailure(Kind.RETRYABLE, "UNSAFE_RESPONSE", "PayMongo's answer could not be read", refundId);
        }
        return entry(data, expectedAmount, refundId);
    }

    private RefundListing.Entry entry(JsonNode node, Long expectedAmount, UUID refundId) {
        JsonNode attributes = node.path("attributes");
        JsonNode amount = attributes.path("amount");
        JsonNode currency = attributes.path("currency");
        JsonNode link = attributes.path("transfer_link");
        JsonNode metadata = attributes.path("metadata").path(REFUND_METADATA_KEY);
        RefundStatus status = attributes.path("status").isString()
                ? ProviderRefund.statusOf(attributes.path("status").asString()) : null;
        if (status == null || !amount.isIntegralNumber() || !amount.canConvertToLong()
                || !currency.isString() || !CURRENCY.equals(currency.asString().toUpperCase(Locale.ROOT))
                || (expectedAmount != null && expectedAmount != amount.longValue())) {
            throw refundFailure(Kind.RETRYABLE, "UNSAFE_RESPONSE", "PayMongo's answer was refused as unsafe",
                    refundId);
        }
        try {
            ProviderRefund refund = new ProviderRefund(node.path("id").isString() ? node.path("id").asString() : null,
                    status, amount.longValue(), link.isString() ? link.asString() : null);
            return new RefundListing.Entry(refund, ours(metadata));
        } catch (IllegalArgumentException e) {
            throw refundFailure(Kind.RETRYABLE, "UNSAFE_RESPONSE", "PayMongo's answer was refused as unsafe",
                    refundId);
        }
    }

    /** The refund row the provider echoed back from our metadata, or null when it is absent or not one of ours. */
    private static UUID ours(JsonNode metadata) {
        if (!metadata.isString()) {
            return null;
        }
        try {
            return UUID.fromString(metadata.asString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * A refused refund, classified by the provider's own error code. Both documented vocabularies are accepted:
     * without the second, an over-refund would be resent until its attempts ran out while the staff screen said the
     * refund was still being confirmed. Anything unrecognised stays retryable, which is the safe direction, because
     * the safety net reads the payment's refunds before it acts.
     */
    private PaymentGatewayException refused(Answer answer, CreateRefundCommand command) {
        for (String code : errorCodes(answer.body())) {
            Classification classification = REFUND_FAILURES.get(code);
            if (classification != null) {
                if (classification.loud()) {
                    LOG.error("A refund was refused for a credentials or provider fault refundId={} "
                            + "providerPaymentId={} code={}", command.refundId(),
                            ProviderIds.mask(command.providerPaymentId()), classification.failureCode());
                }
                return refundFailure(classification.kind(), classification.failureCode(),
                        "PayMongo refused the refund (status %d)".formatted(answer.status()), command.refundId());
            }
        }
        int status = answer.status();
        if (status >= 500 || RETRYABLE_STATUSES.contains(status)) {
            return refundFailure(Kind.RETRYABLE, "HTTP_" + status,
                    "PayMongo is temporarily unavailable (status %d)".formatted(status), command.refundId());
        }
        return refundFailure(Kind.RETRYABLE, "UNSAFE_RESPONSE",
                "PayMongo's answer could not be classified (status %d)".formatted(status), command.refundId());
    }

    /** The {@code code} of every error the answer lists, in order. Nothing else of the body is read or kept. */
    private static List<String> errorCodes(byte[] body) {
        try {
            JsonNode errors = JSON.readTree(body).path("errors");
            if (!errors.isArray()) {
                return List.of();
            }
            List<String> codes = new ArrayList<>();
            for (JsonNode error : errors) {
                JsonNode code = error.path("code");
                if (code.isString()) {
                    codes.add(code.asString().toLowerCase(Locale.ROOT));
                }
            }
            return codes;
        } catch (tools.jackson.core.JacksonException e) {
            return List.of();
        }
    }

    private static String basic(PaymentGatewayCredential credential) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((credential.secretKey() + ":").getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String truncateNote(String note) {
        return note.length() <= MAX_NOTE_LENGTH ? note : note.substring(0, MAX_NOTE_LENGTH);
    }

    /** How one documented provider error code is answered. {@code loud} marks the two an operator must see. */
    private record Classification(Kind kind, String failureCode, boolean loud) {

        static Classification retryable(String failureCode) {
            return new Classification(Kind.RETRYABLE, failureCode, false);
        }

        static Classification rejected(String failureCode) {
            return new Classification(Kind.REJECTED, failureCode, false);
        }

        static Classification loud(String failureCode) {
            return new Classification(Kind.REJECTED, failureCode, true);
        }
    }

    private static PaymentGatewayException refundFailure(Kind kind, String code, String message, UUID refundId) {
        LOG.warn("A refund call failed refundId={} kind={} code={}", refundId, kind, code);
        return new PaymentGatewayException(kind, code, message);
    }

    private Answer sendExpire(ExpireHostedCheckoutCommand command, PaymentGatewayCredential credential) {
        String authorization = "Basic " + Base64.getEncoder()
                .encodeToString((credential.secretKey() + ":").getBytes(StandardCharsets.UTF_8));
        try {
            return client.post()
                    .uri(CHECKOUT_SESSIONS_PATH + "/{sessionId}/expire", command.providerSessionId())
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(IDEMPOTENCY_HEADER, "quickdish:expire:" + command.orderId())
                    .accept(MediaType.APPLICATION_JSON)
                    .exchange((request, response) ->
                            new Answer(response.getStatusCode().value(), readCapped(response.getBody())));
        } catch (RestClientException e) {
            boolean timeout = causedByTimeout(e);
            throw expiryFailure(Kind.RETRYABLE, timeout ? "TIMEOUT" : "IO_ERROR",
                    timeout ? "PayMongo did not answer in time" : "PayMongo could not be reached", command);
        }
    }

    /**
     * A successful answer carries the session as it now stands. Its status decides the outcome: a session PayMongo
     * still reports as payable, or already paid, is never treated as expired, and a status this code does not
     * recognise is read as the expiry it asked for. Anything other than success is ambiguous, so the caller is told
     * the session may still be live and gives nothing up; retryable statuses are raised as retryable.
     */
    private HostedCheckoutExpiry interpretExpiry(Answer answer, ExpireHostedCheckoutCommand command) {
        int status = answer.status();
        if (status >= 200 && status < 300) {
            return parseExpiry(answer.body(), command);
        }
        String code = "HTTP_" + status;
        if (status >= 500 || RETRYABLE_STATUSES.contains(status)) {
            throw expiryFailure(Kind.RETRYABLE, code,
                    "PayMongo is temporarily unavailable (status %d)".formatted(status), command);
        }
        LOG.warn("Hosted checkout expiry was refused providerSessionId={} code={}", command.providerSessionId(),
                code);
        return HostedCheckoutExpiry.ONGOING;
    }

    private HostedCheckoutExpiry parseExpiry(byte[] body, ExpireHostedCheckoutCommand command) {
        String sessionStatus;
        try {
            JsonNode statusNode = JSON.readTree(body).path("data").path("attributes").path("status");
            sessionStatus = statusNode.isString() ? statusNode.asString().toLowerCase(Locale.ROOT) : "";
        } catch (tools.jackson.core.JacksonException e) {
            throw expiryFailure(Kind.RETRYABLE, "INVALID_RESPONSE", "PayMongo's answer could not be read", command);
        }
        return switch (sessionStatus) {
            case "paid", "succeeded" -> HostedCheckoutExpiry.PAID;
            case "active", "unpaid", "processing" -> HostedCheckoutExpiry.ONGOING;
            default -> HostedCheckoutExpiry.EXPIRED;
        };
    }

    private Answer send(CreateHostedCheckoutCommand command, PaymentGatewayCredential credential) {
        byte[] body = JSON.writeValueAsBytes(requestBody(command, credential));
        String authorization = "Basic " + Base64.getEncoder()
                .encodeToString((credential.secretKey() + ":").getBytes(StandardCharsets.UTF_8));
        try {
            return client.post()
                    .uri(CHECKOUT_SESSIONS_PATH)
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .header(IDEMPOTENCY_HEADER, idempotencyKey(command))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)
                    .exchange((request, response) ->
                            new Answer(response.getStatusCode().value(), readCapped(response.getBody())));
        } catch (RestClientException e) {
            boolean timeout = causedByTimeout(e);
            throw failure(Kind.RETRYABLE, timeout ? "TIMEOUT" : "IO_ERROR",
                    timeout ? "PayMongo did not answer in time" : "PayMongo could not be reached", command);
        }
    }

    /** What to do with PayMongo's answer, decided by status first and body second. */
    private HostedCheckoutSession interpret(Answer answer, CreateHostedCheckoutCommand command) {
        int status = answer.status();
        if (status >= 200 && status < 300) {
            return parseSession(answer.body(), command);
        }
        String code = "HTTP_" + status;
        if (status >= 500 || RETRYABLE_STATUSES.contains(status)) {
            throw failure(Kind.RETRYABLE, code, "PayMongo is temporarily unavailable (status %d)".formatted(status),
                    command);
        }
        throw failure(Kind.REJECTED, code, "PayMongo refused the checkout (status %d)".formatted(status), command);
    }

    private HostedCheckoutSession parseSession(byte[] body, CreateHostedCheckoutCommand command) {
        String id;
        String url;
        try {
            JsonNode data = JSON.readTree(body).path("data");
            JsonNode idNode = data.path("id");
            JsonNode urlNode = data.path("attributes").path("checkout_url");
            if (!idNode.isString() || !urlNode.isString()) {
                throw failure(Kind.RETRYABLE, "INVALID_RESPONSE", "PayMongo's answer could not be read", command);
            }
            id = idNode.asString();
            url = urlNode.asString();
        } catch (tools.jackson.core.JacksonException e) {
            throw failure(Kind.RETRYABLE, "INVALID_RESPONSE", "PayMongo's answer could not be read", command);
        }
        try {
            return new HostedCheckoutSession(id, url, null);
        } catch (IllegalArgumentException e) {
            throw failure(Kind.REJECTED, "UNSAFE_RESPONSE", "PayMongo's answer was refused as unsafe", command);
        }
    }

    private static Map<String, Object> requestBody(CreateHostedCheckoutCommand command,
            PaymentGatewayCredential credential) {
        List<Map<String, Object>> lineItems = new ArrayList<>();
        for (Line line : command.lines()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", line.name());
            if (line.description() != null && !line.description().isBlank()) {
                item.put("description", truncate(line.description()));
            }
            item.put("amount", line.unitAmountCentavos());
            item.put("currency", CURRENCY);
            item.put("quantity", line.quantity());
            lineItems.add(item);
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("order_id", command.orderId().toString());
        metadata.put("restaurant_id", command.tenantId().value().toString());
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("line_items", lineItems);
        attributes.put("payment_method_types", credential.enabledMethods());
        attributes.put("reference_number", command.orderNumber());
        attributes.put("success_url", command.successUrl());
        attributes.put("cancel_url", command.cancelUrl());
        attributes.put("pass_on_fees", false);
        attributes.put("send_email_receipt", false);
        attributes.put("metadata", metadata);
        return Map.of("data", Map.of("attributes", attributes));
    }

    /** The same value on every attempt for one order; PayMongo answers a repeat with the original session. */
    static String idempotencyKey(CreateHostedCheckoutCommand command) {
        return "quickdish:checkout:" + command.orderId();
    }

    private static String truncate(String text) {
        return text.length() <= MAX_DESCRIPTION_LENGTH ? text : text.substring(0, MAX_DESCRIPTION_LENGTH - 1) + "\u2026";
    }

    private static byte[] readCapped(InputStream stream) throws IOException {
        try (InputStream in = stream) {
            return in.readNBytes(MAX_RESPONSE_BYTES);
        }
    }

    private static boolean causedByTimeout(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static PaymentGatewayException failure(Kind kind, String code, String message,
            CreateHostedCheckoutCommand command) {
        LOG.warn("Hosted checkout failed orderNumber={} kind={} code={}", command.orderNumber(), kind, code);
        return new PaymentGatewayException(kind, code, message);
    }

    private static PaymentGatewayException expiryFailure(Kind kind, String code, String message,
            ExpireHostedCheckoutCommand command) {
        LOG.warn("Hosted checkout expiry failed providerSessionId={} kind={} code={}",
                command.providerSessionId(), kind, code);
        return new PaymentGatewayException(kind, code, message);
    }

    /** PayMongo's status and (capped) body. It is parsed and then dropped; it is never logged. */
    private record Answer(int status, byte[] body) {

        @Override
        public String toString() {
            return "Answer[status=" + status + "]";
        }
    }
}
