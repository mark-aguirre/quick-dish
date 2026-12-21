package ph.quickdish.api.payment;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import ph.quickdish.api.diningtable.SceneToken;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.ordering.OrderReleasedEvent;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * What the webhook tests share: signing like PayMongo does, building the documented
 * {@code checkout_session.payment.paid} payload, seeding payment-pending orders straight into the database, and
 * recording the domain events the release raises. Signing is written here independently of the production verifier.
 */
final class WebhookTestSupport {

    static final String BILLING_EMAIL = "juan.customer@example.test";

    private WebhookTestSupport() {
    }

    // ------------------------------------------------------------------------------------------------ signing

    static String sign(byte[] body, String secret, long timestamp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A header as PayMongo sends it: the mode's field holds the signature and the other field is empty. */
    static String header(byte[] body, String secret, Instant at, PaymentEnvironment mode) {
        long t = at.getEpochSecond();
        String signature = sign(body, secret, t);
        return mode == PaymentEnvironment.TEST
                ? "t=" + t + ",te=" + signature + ",li="
                : "t=" + t + ",te=,li=" + signature;
    }

    static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------------------------------------ payloads

    /**
     * The provider payment id a paid event of one session reports. It is derived from the session because one
     * provider payment settles exactly one session, which is what {@code payments_provider_payment_key} requires:
     * a fixed id would make two paid orders of one restaurant collide on that unique index.
     */
    static String providerPaymentIdOf(String sessionId) {
        return "pay_" + sessionId.substring(sessionId.indexOf('_') + 1);
    }

    /** The documented paid event, plus customer details that must never be stored or logged. */
    static byte[] paidEvent(String eventId, String sessionId, String reference, Object amount, String currency,
            boolean livemode) {
        return ("""
                {
                  "data": {
                    "id": "%s",
                    "type": "event",
                    "attributes": {
                      "type": "checkout_session.payment.paid",
                      "livemode": %s,
                      "created_at": 1700000000,
                      "updated_at": 1700000000,
                      "data": {
                        "id": "%s",
                        "type": "checkout_session",
                        "attributes": {
                          "reference_number": "%s",
                          "status": "active",
                          "billing": {"name": "Juan Dela Cruz", "email": "%s", "phone": "+639171234567"},
                          "metadata": {"tier": "premium"},
                          "payment_intent": {
                            "id": "pi_Intent000000000001", "type": "payment_intent",
                            "attributes": {"amount": %s, "currency": "%s", "status": "succeeded"}
                          },
                          "payments": [
                            {"id": "%s", "type": "payment",
                             "attributes": {"amount": %s, "fee": 200, "net_amount": 9800, "currency": "%s",
                                            "status": "paid", "payment_intent_id": "pi_Intent000000000001",
                                            "source": {"type": "gcash"}}}
                          ]
                        }
                      }
                    }
                  }
                }
                """.formatted(eventId, livemode, sessionId, reference, BILLING_EMAIL, amount, currency,
                providerPaymentIdOf(sessionId), amount, currency)).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * The documented {@code payment.refunded} event: the resource is the <em>payment</em> and the refund is the
     * newest entry of its {@code refunds} array, which is how the provider carries it.
     */
    static byte[] refundedEvent(String eventId, String providerPaymentId, String providerRefundId, String status,
            long amountCentavos, boolean livemode) {
        return ("""
                {
                  "data": {
                    "id": "%s",
                    "type": "event",
                    "attributes": {
                      "type": "payment.refunded",
                      "livemode": %s,
                      "created_at": 1700000000,
                      "data": {
                        "id": "%s",
                        "type": "payment",
                        "attributes": {
                          "amount": 100000, "currency": "PHP", "status": "paid",
                          "billing": {"name": "Juan Dela Cruz", "email": "%s"},
                          "refunds": [
                            {"id": "%s", "type": "refund",
                             "attributes": {"amount": %d, "currency": "PHP", "status": "%s",
                                            "payment_id": "%s", "reason": "others"}}
                          ]
                        }
                      }
                    }
                  }
                }
                """.formatted(eventId, livemode, providerPaymentId, BILLING_EMAIL, providerRefundId,
                amountCentavos, status, providerPaymentId)).getBytes(StandardCharsets.UTF_8);
    }

    /** The documented {@code payment.refund.updated} event, whose resource is the refund itself. */
    static byte[] refundUpdatedEvent(String eventId, String providerPaymentId, String providerRefundId,
            String status, long amountCentavos, boolean livemode) {
        return ("""
                {
                  "data": {
                    "id": "%s",
                    "type": "event",
                    "attributes": {
                      "type": "payment.refund.updated",
                      "livemode": %s,
                      "created_at": 1700000000,
                      "data": {
                        "id": "%s",
                        "type": "refund",
                        "attributes": {"amount": %d, "currency": "PHP", "status": "%s", "payment_id": "%s",
                                       "reason": "others"}
                      }
                    }
                  }
                }
                """.formatted(eventId, livemode, providerRefundId, amountCentavos, status, providerPaymentId))
                .getBytes(StandardCharsets.UTF_8);
    }

    /** A signed-by-PayMongo event of a type this service does not act on, still naming the checkout session. */
    static byte[] otherEvent(String type, String eventId, String sessionId, boolean livemode) {
        return ("""
                {"data":{"id":"%s","type":"event","attributes":{"type":"%s","livemode":%s,"created_at":1700000000,
                 "data":{"id":"%s","type":"checkout_session","attributes":{"status":"expired"}}}}}
                """.formatted(eventId, type, livemode, sessionId)).getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------------------------------------- seeding

    /** One restaurant's payment-pending order with its PayMongo checkout session. */
    record SeededOrder(UUID restaurantId, UUID orderId, UUID publicId, String orderNumber, long total,
            String sessionId, String token) {
    }

    static UUID restaurant(JdbcTemplate jdbc, String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    static UUID table(JdbcTemplate jdbc, SceneTokenService scenes, UUID restaurantId, String label) {
        SceneToken token = scenes.issue();
        UUID id = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, scene_token_key_version, "
                + "scene_token_nonce, scene_token_ciphertext) values (?, ?, ?, ?, 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", id, restaurantId, label, token.hash());
        return id;
    }

    /**
     * An order {@code AWAITING_PAYMENT} (version 0, one timeline entry) and its payment in {@code paymentStatus}
     * with a stored checkout session, as the checkout step leaves them.
     */
    static SeededOrder order(JdbcTemplate jdbc, UUID restaurantId, UUID tableId, int sequence, long total,
            PaymentEnvironment environment, String paymentStatus) {
        UUID orderId = UUID.randomUUID();
        UUID publicId = UUID.randomUUID();
        String number = "20260101-%04d".formatted(sequence);
        String token = UUID.randomUUID().toString().replace("-", "") + "abcdefghijk"; // 43 URL-safe characters
        String session = "cs_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("insert into orders (id, restaurant_id, public_id, table_id, table_label, restaurant_name, "
                + "order_number, order_date, status, version, total_centavos, client_request_id, "
                + "request_fingerprint, access_token_hash, access_token_key_version, access_token_nonce, "
                + "access_token_ciphertext) values (?, ?, ?, ?, 'Table 7', 'Casa', ?, date '2026-01-01', "
                + "'AWAITING_PAYMENT', 0, ?, ?, ?, ?, 1, decode('000000000000000000000000', 'hex'), ?)",
                orderId, restaurantId, publicId, tableId, number, total, UUID.randomUUID(), new byte[32],
                sha256(token.getBytes(StandardCharsets.US_ASCII)), new byte[59]);
        jdbc.update("insert into order_status_events (id, restaurant_id, order_id, sequence, status, occurred_at) "
                + "values (?, ?, ?, 1, 'AWAITING_PAYMENT', now())", UUID.randomUUID(), restaurantId, orderId);
        // One line, as a checkout always leaves: its routing decides the work releasing the order opens, and an
        // order with no line at all has none, which would complete it the moment it is paid.
        UUID category = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", category, restaurantId, "Mains " + category);
        UUID product = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, display_position, "
                + "available) values (?, ?, ?, ?, ?, 0, true)", product, restaurantId, category,
                "Lunch " + product, total);
        jdbc.update("insert into order_items (id, restaurant_id, order_id, position, product_id, product_name, "
                + "unit_price_centavos, quantity, note, line_total_centavos) values (?, ?, ?, 0, ?, 'Lunch', ?, 1, "
                + "null, ?)", UUID.randomUUID(), restaurantId, orderId, product, total, total);
        jdbc.update("insert into payments (id, restaurant_id, order_id, provider, environment, status, "
                + "amount_centavos, provider_session_id, checkout_url, attempt_count) values "
                + "(?, ?, ?, 'PAYMONGO', ?, ?, ?, ?, ?, 1)", UUID.randomUUID(), restaurantId, orderId,
                environment.name(), paymentStatus, total, session, "https://checkout.paymongo.com/" + session
                        + "#frag");
        return new SeededOrder(restaurantId, orderId, publicId, number, total, session, token);
    }

    // ------------------------------------------------------------------------------------------------------ http

    record Response(int status, String body, java.net.http.HttpHeaders headers) {
    }

    static Response post(HttpClient http, int port, String path, byte[] body, String signature,
            String contentType) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", contentType)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            if (signature != null) {
                request.header("Paymongo-Signature", signature);
            }
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body(), response.headers());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static Response send(HttpClient http, int port, String method, String path) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .timeout(Duration.ofSeconds(20))
                    .method(method, HttpRequest.BodyPublishers.noBody()).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body(), response.headers());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ----------------------------------------------------------------------------------------- domain events

    /** Records every order released to the kitchen; can be told to fail once, to prove the release is atomic. */
    static class ReleaseRecorder {

        final List<OrderReleasedEvent> events = new CopyOnWriteArrayList<>();
        volatile boolean failNext;

        @EventListener
        void on(OrderReleasedEvent event) {
            if (failNext) {
                failNext = false;
                throw new IllegalStateException("listener failed");
            }
            events.add(event);
        }
    }

    static Map<String, Object> only(List<Map<String, Object>> rows) {
        if (rows.size() != 1) {
            throw new AssertionError("expected one row but found " + rows.size());
        }
        return rows.getFirst();
    }
}
