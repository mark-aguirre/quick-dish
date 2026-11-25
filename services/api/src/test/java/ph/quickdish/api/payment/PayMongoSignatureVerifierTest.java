package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import ph.quickdish.api.payment.PayMongoSignatureVerifier.Failure;
import ph.quickdish.api.payment.PayMongoSignatureVerifier.VerificationResult;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * The PayMongo signature check against fixtures whose HMAC was computed outside this code base (PowerShell
 * {@code HMACSHA256}), so the verifier cannot agree with itself by construction.
 */
class PayMongoSignatureVerifierTest {

    private static final String SECRET = "whsk_FixtureSecret0123456789abcdef";
    private static final byte[] BODY = ("{\"data\":{\"id\":\"evt_FIXTURE0000000000000001\",\"type\":\"event\","
            + "\"attributes\":{\"type\":\"checkout_session.payment.paid\",\"livemode\":false}}}")
            .getBytes(StandardCharsets.UTF_8);
    private static final long T = 1_700_000_000L;
    /** HMAC-SHA256 of "1700000000." + BODY under SECRET, lowercase hex. */
    private static final String SIGNATURE = "3aca456f15bb032afc31f840f2cf3f0befe661afe7a39c1b97c9913b7edcc518";
    private static final Instant NOW = Instant.ofEpochSecond(T);

    private final PayMongoSignatureVerifier verifier = new PayMongoSignatureVerifier();

    private static String testHeader(String te) {
        return "t=" + T + ",te=" + te + ",li=";
    }

    private VerificationResult verify(byte[] body, String header, String secret, PaymentEnvironment mode,
            Instant now) {
        return verifier.verify(body, header, secret, mode, now);
    }

    @Test
    void acceptsTheDocumentedTestModeHeader() {
        assertThat(verify(BODY, testHeader(SIGNATURE), SECRET, PaymentEnvironment.TEST, NOW).valid()).isTrue();
    }

    @Test
    void acceptsTheDocumentedLiveModeHeader() {
        String header = "t=" + T + ",te=,li=" + SIGNATURE;
        assertThat(verify(BODY, header, SECRET, PaymentEnvironment.LIVE, NOW).valid()).isTrue();
    }

    @Test
    void acceptsAnyOrderOfPartsAndUppercaseHex() {
        String header = "li=,te=" + SIGNATURE.toUpperCase() + ",t=" + T;
        assertThat(verify(BODY, header, SECRET, PaymentEnvironment.TEST, NOW).valid()).isTrue();
    }

    @Test
    void aTestModeSignatureNeverSatisfiesALiveEndpointAndTheOtherWayRound() {
        VerificationResult live = verify(BODY, testHeader(SIGNATURE), SECRET, PaymentEnvironment.LIVE, NOW);
        assertThat(live.valid()).isFalse();
        assertThat(live.failure()).isEqualTo(Failure.SIGNATURE_MISSING);
        String liveHeader = "t=" + T + ",te=,li=" + SIGNATURE;
        VerificationResult test = verify(BODY, liveHeader, SECRET, PaymentEnvironment.TEST, NOW);
        assertThat(test.valid()).isFalse();
        assertThat(test.failure()).isEqualTo(Failure.SIGNATURE_MISSING);
    }

    @Test
    void aValidSignatureInTheWrongFieldForTheModeIsNotUsed() {
        // The correct HMAC sits in li, but the endpoint is a test endpoint, and te holds a different value.
        String header = "t=" + T + ",te=" + "0".repeat(64) + ",li=" + SIGNATURE;
        VerificationResult result = verify(BODY, header, SECRET, PaymentEnvironment.TEST, NOW);
        assertThat(result.valid()).isFalse();
        assertThat(result.failure()).isEqualTo(Failure.SIGNATURE_MISMATCH);
    }

    @Test
    void rejectsAWrongSecret() {
        VerificationResult result = verify(BODY, testHeader(SIGNATURE), SECRET + "x", PaymentEnvironment.TEST, NOW);
        assertThat(result.failure()).isEqualTo(Failure.SIGNATURE_MISMATCH);
    }

    @Test
    void rejectsAnyChangeToTheBodyEvenWhitespace() {
        byte[] spaced = new String(BODY, StandardCharsets.UTF_8).replace("\"type\":\"event\"", "\"type\": \"event\"")
                .getBytes(StandardCharsets.UTF_8);
        assertThat(verify(spaced, testHeader(SIGNATURE), SECRET, PaymentEnvironment.TEST, NOW).failure())
                .isEqualTo(Failure.SIGNATURE_MISMATCH);
        byte[] flipped = BODY.clone();
        flipped[flipped.length - 2] ^= 0x01;
        assertThat(verify(flipped, testHeader(SIGNATURE), SECRET, PaymentEnvironment.TEST, NOW).failure())
                .isEqualTo(Failure.SIGNATURE_MISMATCH);
        byte[] reencoded = new String(BODY, StandardCharsets.UTF_8).concat("\n").getBytes(StandardCharsets.UTF_8);
        assertThat(verify(reencoded, testHeader(SIGNATURE), SECRET, PaymentEnvironment.TEST, NOW).failure())
                .isEqualTo(Failure.SIGNATURE_MISMATCH);
    }

    @Test
    void theTimestampIsPartOfTheSignedText() {
        String header = "t=" + (T + 1) + ",te=" + SIGNATURE + ",li=";
        assertThat(verify(BODY, header, SECRET, PaymentEnvironment.TEST, NOW).failure())
                .isEqualTo(Failure.SIGNATURE_MISMATCH);
    }

    @Test
    void acceptsTimestampsUpToFiveMinutesAwayInEitherDirection() {
        assertThat(verify(BODY, testHeader(SIGNATURE), SECRET, PaymentEnvironment.TEST,
                NOW.plus(Duration.ofMinutes(5))).valid()).isTrue();
        assertThat(verify(BODY, testHeader(SIGNATURE), SECRET, PaymentEnvironment.TEST,
                NOW.minus(Duration.ofMinutes(5))).valid()).isTrue();
    }

    @Test
    void rejectsTimestampsMoreThanFiveMinutesAwayInEitherDirection() {
        Instant old = NOW.plus(Duration.ofMinutes(5)).plusSeconds(1);
        Instant future = NOW.minus(Duration.ofMinutes(5)).minusSeconds(1);
        for (Instant now : List.of(old, future)) {
            VerificationResult result = verify(BODY, testHeader(SIGNATURE), SECRET, PaymentEnvironment.TEST, now);
            assertThat(result.valid()).isFalse();
            assertThat(result.failure()).isEqualTo(Failure.TIMESTAMP_OUT_OF_RANGE);
        }
    }

    static List<String> malformedHeaders() {
        String hex = "a".repeat(64);
        return List.of(
                "",
                "   ",
                "garbage",
                "t=,te=abc,li=",
                "t=abc,te=" + hex + ",li=",
                "t=-1700000000,te=" + hex + ",li=",
                "t=17000000001234567890,te=" + hex + ",li=",
                "t=1700000000,te=" + "g".repeat(64) + ",li=",
                "t=1700000000,te=abc",
                "te=" + hex + ",li=",
                "t=1700000000,t=1700000000,te=" + hex + ",li=",
                "t=1700000000,te=" + hex + ",te=" + hex + ",li=",
                "t=1700000000;te=" + hex,
                "t=1700000000,,te=" + hex,
                "t=1700000000,te",
                "t=1700000000,=,te=" + hex,
                "t=1700000000, te=" + hex,
                "t=1700000000,te=" + hex + ",li=" + "b".repeat(63));
    }

    @ParameterizedTest
    @MethodSource("malformedHeaders")
    void rejectsMalformedHeadersWithoutThrowing(String header) {
        VerificationResult result = verify(BODY, header, SECRET, PaymentEnvironment.TEST, NOW);
        assertThat(result.valid()).isFalse();
        assertThat(result.failure()).isIn(Failure.MALFORMED_HEADER, Failure.SIGNATURE_MISSING);
    }

    @Test
    void rejectsANullOrAbsentHeader() {
        assertThat(verify(BODY, null, SECRET, PaymentEnvironment.TEST, NOW).failure())
                .isEqualTo(Failure.MALFORMED_HEADER);
    }

    @Test
    void rejectsAnAbsentOrEmptySecretInsteadOfSigningWithAnEmptyKey() {
        // HMAC under an empty key is computable by anyone, so it must never validate.
        String forgedWithEmptyKey = "ea4a38dafb85a5cd2fc5f1b15d5fd2e7bcc1fa6d1b1d4f2b3d2e6a8d7c6b5a49";
        assertThat(verify(BODY, testHeader(forgedWithEmptyKey), "", PaymentEnvironment.TEST, NOW).valid()).isFalse();
        assertThat(verify(BODY, testHeader(SIGNATURE), null, PaymentEnvironment.TEST, NOW).valid()).isFalse();
    }

    @Test
    void rejectsAnAbsentBody() {
        assertThat(verify(null, testHeader(SIGNATURE), SECRET, PaymentEnvironment.TEST, NOW).valid()).isFalse();
    }

    @Test
    void aSignatureOfTheWrongLengthIsAMismatchNotAnError() {
        for (String shorter : List.of("a", SIGNATURE.substring(0, 63), SIGNATURE + "0")) {
            assertThat(verify(BODY, testHeader(shorter), SECRET, PaymentEnvironment.TEST, NOW).valid()).isFalse();
        }
    }

    @Test
    void theResultAndItsDescriptionNeverEchoTheSecretSignatureOrBody() {
        VerificationResult result = verify(BODY, testHeader(SIGNATURE), SECRET + "x", PaymentEnvironment.TEST, NOW);
        assertThat(result.toString()).doesNotContain(SECRET).doesNotContain(SIGNATURE)
                .doesNotContain("evt_FIXTURE");
    }
}
