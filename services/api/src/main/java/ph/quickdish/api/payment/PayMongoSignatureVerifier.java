package ph.quickdish.api.payment;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Checks PayMongo's {@code Paymongo-Signature} header ({@code t=<unix seconds>,te=<test signature>,li=<live
 * signature>}). The signature is the lowercase hex of HMAC-SHA256, keyed with the webhook endpoint's secret, over the
 * text {@code "{t}.{raw body}"}, where the body is exactly the bytes that were received.
 *
 * <p>The endpoint decides the mode, never the sender: a test endpoint looks only at {@code te} and a live endpoint
 * only at {@code li}, so a signature produced for the other mode (or an empty field) never validates. The timestamp
 * must be within five minutes of {@code now} in either direction. The comparison is constant time
 * ({@link MessageDigest#isEqual}). Nothing here logs, throws on hostile input, or echoes the secret, the signature or
 * the body: a result carries only a reason code.
 */
@Component
final class PayMongoSignatureVerifier {

    /** How far the signed timestamp may be from the receiver's clock, in either direction. */
    static final Duration TOLERANCE = Duration.ofMinutes(5);

    private static final String HMAC = "HmacSHA256";
    private static final Pattern TIMESTAMP = Pattern.compile("[0-9]{1,12}");
    private static final Pattern SIGNATURE = Pattern.compile("(?:[0-9A-Fa-f]{64})?");

    /** Why a signature was refused. The reason is for diagnosis only and is never sent to the caller. */
    enum Failure {
        /** The input was unusable: no body or no secret. */
        INVALID_INPUT,
        /** The header is absent, not made of {@code key=value} parts, repeats a part or has a malformed value. */
        MALFORMED_HEADER,
        /** The header has no signature for this endpoint's mode (a test header on a live endpoint, or the reverse). */
        SIGNATURE_MISSING,
        /** The timestamp is more than five minutes from now. */
        TIMESTAMP_OUT_OF_RANGE,
        /** The signature does not match the body, timestamp and secret. */
        SIGNATURE_MISMATCH
    }

    /**
     * The verdict. It deliberately carries no input values, so logging it cannot leak the secret, the signature or the
     * payload.
     *
     * @param failure {@code null} when the signature is valid
     */
    record VerificationResult(Failure failure) {

        static VerificationResult ok() {
            return new VerificationResult(null);
        }

        static VerificationResult failed(Failure failure) {
            return new VerificationResult(Objects.requireNonNull(failure, "failure"));
        }

        boolean valid() {
            return failure == null;
        }
    }

    /**
     * @param rawBody the request body exactly as received
     * @param header the {@code Paymongo-Signature} header value, or {@code null} when absent
     * @param webhookSecret the endpoint's signing secret for this restaurant and mode
     * @param expectedMode {@link PaymentEnvironment#TEST} reads {@code te}; {@link PaymentEnvironment#LIVE} reads
     *        {@code li}
     * @param now the receiver's current time
     */
    VerificationResult verify(byte[] rawBody, String header, String webhookSecret, PaymentEnvironment expectedMode,
            Instant now) {
        Objects.requireNonNull(expectedMode, "expectedMode");
        Objects.requireNonNull(now, "now");
        if (rawBody == null || webhookSecret == null || webhookSecret.isEmpty()) {
            return VerificationResult.failed(Failure.INVALID_INPUT);
        }
        Parts parts = Parts.parse(header);
        if (parts == null) {
            return VerificationResult.failed(Failure.MALFORMED_HEADER);
        }
        String claimed = expectedMode == PaymentEnvironment.LIVE ? parts.live : parts.test;
        if (claimed == null || claimed.isEmpty()) {
            return VerificationResult.failed(Failure.SIGNATURE_MISSING);
        }
        long seconds = Long.parseLong(parts.timestamp);
        Duration distance = Duration.between(Instant.ofEpochSecond(seconds), now).abs();
        if (distance.compareTo(TOLERANCE) > 0) {
            return VerificationResult.failed(Failure.TIMESTAMP_OUT_OF_RANGE);
        }
        byte[] expected = hmacHex(parts.timestamp, rawBody, webhookSecret);
        byte[] provided = claimed.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, provided)
                ? VerificationResult.ok()
                : VerificationResult.failed(Failure.SIGNATURE_MISMATCH);
    }

    private static byte[] hmacHex(String timestamp, byte[] rawBody, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC));
            mac.update(timestamp.getBytes(StandardCharsets.US_ASCII));
            mac.update((byte) '.');
            mac.update(rawBody);
            return HexFormat.of().formatHex(mac.doFinal()).getBytes(StandardCharsets.US_ASCII);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            // HmacSHA256 is mandatory in every Java runtime, and a non-empty key is always valid.
            throw new IllegalStateException("HMAC-SHA256 is unavailable", null);
        }
    }

    /** The three recognised parts of a header; unknown parts are ignored, repeated known parts are refused. */
    private record Parts(String timestamp, String test, String live) {

        static Parts parse(String header) {
            if (header == null || header.isBlank() || header.length() > 512) {
                return null;
            }
            String timestamp = null;
            String test = null;
            String live = null;
            for (String part : header.split(",", -1)) {
                int equals = part.indexOf('=');
                if (equals <= 0) {
                    return null;
                }
                String key = part.substring(0, equals);
                String value = part.substring(equals + 1);
                switch (key) {
                    case "t" -> {
                        if (timestamp != null || !TIMESTAMP.matcher(value).matches()) {
                            return null;
                        }
                        timestamp = value;
                    }
                    case "te" -> {
                        if (test != null || !SIGNATURE.matcher(value).matches()) {
                            return null;
                        }
                        test = value;
                    }
                    case "li" -> {
                        if (live != null || !SIGNATURE.matcher(value).matches()) {
                            return null;
                        }
                        live = value;
                    }
                    default -> {
                        // Not ours; a future version of the header may add parts.
                    }
                }
            }
            return timestamp == null ? null : new Parts(timestamp, test, live);
        }
    }
}
