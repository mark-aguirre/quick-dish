package ph.quickdish.api.payment;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import ph.quickdish.api.payment.CreateHostedCheckoutCommand.Line;
import ph.quickdish.api.payment.PaymentGatewayException.Kind;
import ph.quickdish.api.tenant.PaymentCredentialService;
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
    private static final Set<Integer> RETRYABLE_STATUSES = Set.of(408, 409, 425, 429);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PaymentCredentialService credentials;
    private final RestClient client;

    PayMongoGateway(PaymentCredentialService credentials, PaymentProperties properties) {
        this.credentials = Objects.requireNonNull(credentials, "credentials");
        PaymentProperties.PayMongo settings = properties.paymongo();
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

    /**
     * Not implemented yet: the refund create, list and retrieve calls arrive with the gateway work. Until then a
     * refund asked of it is reported as retryable, so the refund row stays requested for the safety net instead of
     * being recorded as a success or a failure that never happened.
     */
    @Override
    public ProviderRefund createRefund(CreateRefundCommand command) {
        throw new PaymentGatewayException(Kind.RETRYABLE, "REFUND_NOT_IMPLEMENTED",
                "The PayMongo refund call is not implemented yet");
    }

    /** Not implemented yet, for the same reason as {@link #createRefund}. */
    @Override
    public RefundListing listRefunds(ListRefundsCommand command) {
        throw new PaymentGatewayException(Kind.RETRYABLE, "REFUND_NOT_IMPLEMENTED",
                "The PayMongo refund listing is not implemented yet");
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
