package ph.quickdish.api.payment;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.payment.PaymentWebhookInboxService.Receipt;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * PayMongo's webhook endpoints: {@code POST /api/webhooks/paymongo/test} and {@code POST /api/webhooks/paymongo/live}.
 * They are public (PayMongo carries no bearer token); the {@code Paymongo-Signature} header is the credential, and it
 * is checked against the restaurant's own webhook secret for the endpoint's environment before anything is stored.
 *
 * <p>The body is read as the raw bytes that arrived, with no JSON mapping, no charset conversion and no form parsing,
 * because the signature covers those exact bytes. It is bounded: a body over {@value #MAX_BODY_BYTES} bytes is refused
 * with {@code 413} before it is read in full. Every request that cannot be verified gets the same {@code 401}.
 *
 * <p>The acknowledgement is a small JSON body ({@code {"status":"accepted|duplicate|ignored"}}) written with an
 * explicit content type, so whatever {@code Accept} header PayMongo sends cannot turn a stored event into a 406.
 */
@RestController
@RequestMapping("/api/webhooks/paymongo")
class PayMongoWebhookController {

    /** The largest body accepted. A documented paid event is a few kilobytes. */
    static final int MAX_BODY_BYTES = 256 * 1024;
    static final String SIGNATURE_HEADER = "Paymongo-Signature";

    private final PaymentWebhookInboxService inbox;

    PayMongoWebhookController(PaymentWebhookInboxService inbox) {
        this.inbox = inbox;
    }

    @PostMapping("/test")
    ResponseEntity<String> receiveTest(HttpServletRequest request) {
        return handle(PaymentEnvironment.TEST, request);
    }

    @PostMapping("/live")
    ResponseEntity<String> receiveLive(HttpServletRequest request) {
        return handle(PaymentEnvironment.LIVE, request);
    }

    private ResponseEntity<String> handle(PaymentEnvironment environment, HttpServletRequest request) {
        byte[] body = readBounded(request);
        Receipt receipt = inbox.receive(environment, body, signatureOf(request));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"status\":\"" + receipt.label() + "\"}");
    }

    /** The one signature header; a repeated header is ambiguous, so it is passed on as unusable. */
    private static String signatureOf(HttpServletRequest request) {
        List<String> values = Collections.list(request.getHeaders(SIGNATURE_HEADER));
        return values.size() == 1 ? values.getFirst() : null;
    }

    private static byte[] readBounded(HttpServletRequest request) {
        long declared = request.getContentLengthLong();
        if (declared > MAX_BODY_BYTES) {
            throw tooLarge();
        }
        try {
            byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (body.length > MAX_BODY_BYTES) {
                throw tooLarge();
            }
            return body;
        } catch (IOException e) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "The request body could not be read.");
        }
    }

    private static ApiProblemException tooLarge() {
        return new ApiProblemException(HttpStatus.CONTENT_TOO_LARGE, "The request body is too large.");
    }
}
