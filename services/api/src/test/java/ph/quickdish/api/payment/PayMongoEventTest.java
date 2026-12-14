package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static ph.quickdish.api.payment.WebhookTestSupport.paidEvent;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PayMongoEventTest {

    @Test
    void readsAnAllowlistedPaymentMethodFromTheVerifiedPaidPayment() {
        PayMongoEvent event = parse(paidEvent("evt_Method00000000000001", "cs_Method00000000000001",
                "20260101-0001", 78_000, "PHP", false));

        assertThat(event.paymentMethod()).isEqualTo("gcash");
    }

    @Test
    void ignoresMissingOrUnsupportedPaymentMethods() {
        String payload = new String(paidEvent("evt_Method00000000000002", "cs_Method00000000000002",
                "20260101-0002", 78_000, "PHP", false), StandardCharsets.UTF_8);

        assertThat(parse(payload.replace("\"source\": {\"type\": \"gcash\"}", "\"source\": {}")
                .getBytes(StandardCharsets.UTF_8)).paymentMethod()).isNull();
        assertThat(parse(payload.replace("\"gcash\"", "\"bank_transfer\"")
                .getBytes(StandardCharsets.UTF_8)).paymentMethod()).isNull();
    }

    // ---------------------------------------------------------------------------------------- refund events

    @Test
    void readsARefundFromThePaymentsOwnRefundsArray() {
        PayMongoEvent event = parse(WebhookTestSupport.refundedEvent("evt_Refund00000000000001",
                "pay_Refund00000000000001", "ref_Refund00000000000001", "succeeded", 14_286, false));

        assertThat(event.type()).isEqualTo(PayMongoEvent.REFUNDED_TYPE);
        assertThat(event.refundId()).isEqualTo("ref_Refund00000000000001");
        assertThat(event.refundStatus()).isEqualTo("succeeded");
        assertThat(event.refundAmountCentavos()).isEqualTo(14_286);
        assertThat(event.refundPaymentId()).isEqualTo("pay_Refund00000000000001");
        assertThat(event.livemode()).isFalse();
    }

    @Test
    void readsARefundWhoseResourceIsTheRefundItself() {
        PayMongoEvent event = parse(WebhookTestSupport.refundUpdatedEvent("evt_Refund00000000000002",
                "pay_Refund00000000000002", "ref_Refund00000000000002", "processing", 14_286, false));

        assertThat(event.type()).isEqualTo(PayMongoEvent.REFUND_UPDATED_TYPE);
        assertThat(event.refundId()).isEqualTo("ref_Refund00000000000002");
        assertThat(event.refundStatus()).isEqualTo("processing");
        assertThat(event.refundPaymentId()).isEqualTo("pay_Refund00000000000002");
    }

    @ParameterizedTest
    @ValueSource(strings = {"pending", "processing", "succeeded", "failed"})
    void eachDocumentedRefundStatusIsKeptExactlyAsGiven(String status) {
        assertThat(parse(WebhookTestSupport.refundedEvent("evt_Refund00000000000003",
                "pay_Refund00000000000003", "ref_Refund00000000000003", status, 100, false)).refundStatus())
                .isEqualTo(status);
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancelled", "refunded", "SUCCEEDED", "", "succeeded "})
    void aFifthRefundStatusValueIsDropped(String status) {
        assertThat(parse(WebhookTestSupport.refundedEvent("evt_Refund00000000000004",
                "pay_Refund00000000000004", "ref_Refund00000000000004", status, 100, false)).refundStatus())
                .isNull();
    }

    @Test
    void aMalformedRefundIdIsDroppedAndCarriesNoStatusWithIt() {
        String payload = new String(WebhookTestSupport.refundedEvent("evt_Refund00000000000005",
                "pay_Refund00000000000005", "ref_Refund00000000000005", "succeeded", 100, false),
                StandardCharsets.UTF_8);

        PayMongoEvent event = parse(payload.replace("ref_Refund00000000000005", "refund_oops")
                .getBytes(StandardCharsets.UTF_8));

        assertThat(event.refundId()).isNull();
        assertThat(event.refundStatus()).isNull();
        assertThat(event.refundAmountCentavos()).isNull();
    }

    @Test
    void aRefundAmountThatIsNotAPositiveIntegerIsDropped() {
        assertThat(parse(WebhookTestSupport.refundedEvent("evt_Refund00000000000006",
                "pay_Refund00000000000006", "ref_Refund00000000000006", "succeeded", 0, false))
                .refundAmountCentavos()).isNull();
        assertThat(parse(WebhookTestSupport.refundedEvent("evt_Refund00000000000007",
                "pay_Refund00000000000007", "ref_Refund00000000000007", "succeeded", -5, false))
                .refundAmountCentavos()).isNull();
    }

    @Test
    void theUnverifiedLookupFindsThePaymentAndTheRefundARefundEventNames() {
        byte[] payload = WebhookTestSupport.refundedEvent("evt_Refund00000000000008",
                "pay_Refund00000000000008", "ref_Refund00000000000008", "succeeded", 100, false);

        assertThat(PayMongoEvent.refundPaymentIdOf(PayMongoEvent.parse(payload).orElseThrow()))
                .contains("pay_Refund00000000000008");
        assertThat(PayMongoEvent.refundIdOf(PayMongoEvent.parse(payload).orElseThrow()))
                .contains("ref_Refund00000000000008");
        // A refund event names no checkout session at all, which is why the refund lookup exists.
        assertThat(PayMongoEvent.sessionIdOf(PayMongoEvent.parse(payload).orElseThrow())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}",
            "{\"data\":{\"attributes\":{\"data\":{\"attributes\":{\"refunds\":\"not-an-array\"}}}}}",
            "{\"data\":{\"attributes\":{\"data\":{\"attributes\":{\"refunds\":[1,2,3]}}}}}",
            "{\"data\":{\"attributes\":{\"data\":{\"attributes\":{\"refunds\":[{}]}}}}}",
            "{\"data\":{\"attributes\":{\"data\":{\"id\":[\"ref_AbCdEf1234567890\"]}}}}",
            "{\"data\":{\"attributes\":{\"data\":null}}}"})
    void hostileRefundShapesNeverThrowAndYieldNothing(String body) {
        PayMongoEvent event = parse(body.getBytes(StandardCharsets.UTF_8));

        assertThat(event.refundId()).isNull();
        assertThat(event.refundStatus()).isNull();
        assertThat(event.refundAmountCentavos()).isNull();
        assertThat(PayMongoEvent.refundIdOf(PayMongoEvent.parse(body.getBytes(StandardCharsets.UTF_8))
                .orElseThrow())).isEmpty();
    }

    @Test
    void theNewestEntryOfTheRefundsArrayIsTheOneRead() {
        String body = """
                {"data":{"id":"evt_Refund00000000000009","attributes":{"type":"payment.refunded",
                 "livemode":false,"data":{"id":"pay_Refund00000000000009","attributes":{"refunds":[
                   {"id":"ref_Older000000000001","attributes":{"amount":100,"status":"succeeded",
                    "payment_id":"pay_Refund00000000000009"}},
                   {"id":"ref_Newer000000000001","attributes":{"amount":250,"status":"pending",
                    "payment_id":"pay_Refund00000000000009"}}]}}}}}
                """;

        PayMongoEvent event = parse(body.getBytes(StandardCharsets.UTF_8));

        assertThat(event.refundId()).isEqualTo("ref_Newer000000000001");
        assertThat(event.refundAmountCentavos()).isEqualTo(250);
        assertThat(event.refundStatus()).isEqualTo("pending");
    }

    @Test
    void aPaidEventCarriesNoRefundFields() {
        PayMongoEvent event = parse(paidEvent("evt_Method00000000000003", "cs_Method00000000000003",
                "20260101-0003", 78_000, "PHP", false));

        assertThat(event.refundId()).isNull();
        assertThat(event.refundStatus()).isNull();
        assertThat(event.refundAmountCentavos()).isNull();
    }

    private static PayMongoEvent parse(byte[] payload) {
        return PayMongoEvent.from(PayMongoEvent.parse(payload).orElseThrow());
    }
}
