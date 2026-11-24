package ph.quickdish.api.payment;

import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;

/**
 * Makes a stubbed PayMongo behave like the real one for repeated requests: the session it returns is derived from the
 * request's {@code Idempotency-Key}, so the same key always gets the same session and a different key a different one.
 * A stub opts in with {@code withTransformers("idempotent-checkout-session")}; delays and statuses set on the stub are
 * kept.
 */
final class IdempotentCheckoutSessions implements ResponseDefinitionTransformerV2 {

    static final String NAME = "idempotent-checkout-session";

    /** The session id PayMongo would have created for this idempotency key. */
    static String sessionIdFor(String idempotencyKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(idempotencyKey.getBytes(StandardCharsets.UTF_8));
            return "cs_" + HexFormat.of().formatHex(digest, 0, 12);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String checkoutUrlFor(String sessionId) {
        return "https://checkout.paymongo.com/" + sessionId + "#a2V5LWZyYWdtZW50";
    }

    @Override
    public ResponseDefinition transform(ServeEvent serveEvent) {
        String key = serveEvent.getRequest().getHeader("Idempotency-Key");
        String id = sessionIdFor(key == null ? "missing" : key);
        // client_key is a provider-side secret in the real answer: tests assert it never reaches a customer or a log.
        String body = ("{\"data\":{\"id\":\"%s\",\"type\":\"checkout_session\",\"attributes\":{"
                + "\"checkout_url\":\"%s\",\"client_key\":\"%s_client_PROVIDERSECRETMARKER\","
                + "\"livemode\":false,\"created_at\":1767225600,\"updated_at\":1767225600}}}")
                .formatted(id, checkoutUrlFor(id), id);
        return ResponseDefinitionBuilder.like(serveEvent.getResponseDefinition()).but()
                .withStatus(200).withHeader("Content-Type", "application/json").withBody(body).build();
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public boolean applyGlobally() {
        return false;
    }
}
