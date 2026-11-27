package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static ph.quickdish.api.payment.WebhookTestSupport.paidEvent;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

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

    private static PayMongoEvent parse(byte[] payload) {
        return PayMongoEvent.from(PayMongoEvent.parse(payload).orElseThrow());
    }
}
