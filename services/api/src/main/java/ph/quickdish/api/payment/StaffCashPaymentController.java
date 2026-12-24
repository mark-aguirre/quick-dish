package ph.quickdish.api.payment;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.ordering.CanonicalUuidDeserializer;
import ph.quickdish.api.payment.CashPaymentViews.CashPayment;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * Taking cash at the counter, for an order or for one share of a tab. Transport only: the restaurant and the staff
 * member who took the money come from the verified access token, never from the body, which can carry no price and
 * no change amount.
 *
 * <p>A tender that collected money answers {@code 201}; a repeat of the same {@code clientRequestId} answers
 * {@code 200} with the tender it already took. There is no {@code Location} header — a payment has no URL of its
 * own — and no receipt is issued here: the console reads the subject's receipt route once this answers.
 */
@RestController
class StaffCashPaymentController {

    private final CashPaymentService cash;

    StaffCashPaymentController(CashPaymentService cash) {
        this.cash = cash;
    }

    @PostMapping(path = "/api/staff/v1/orders/{orderId}/cash-payment",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<CashPayment> collectForOrder(@PathVariable UUID orderId, @RequestBody CashTenderBody body) {
        return answer(cash.collectForOrder(orderId, body.toCommand()));
    }

    @PostMapping(path = "/api/staff/v1/tabs/{tabId}/shares/{shareId}/cash-payment",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<CashPayment> collectForShare(@PathVariable UUID tabId, @PathVariable UUID shareId,
            @RequestBody CashTenderBody body) {
        return answer(cash.collectForShare(tabId, shareId, body.toCommand()));
    }

    private static ResponseEntity<CashPayment> answer(CashPayment collected) {
        return ResponseEntity.status(collected.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(collected);
    }

    /** The wire body: a request key, what the customer handed over, and the amount the screen showed. */
    /**
     * @param registerId the drawer this terminal is bound to, which is the till the notes went into. Optional:
     *        a terminal that names none is resolved against the one open drawer, which is every restaurant with a
     *        single register. With several open it is refused, because the money has to be counted somewhere.
     */
    record CashTenderBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            long tenderedCentavos, long expectedAmountDueCentavos,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID registerId) {

        CashTenderCommand toCommand() {
            return new CashTenderCommand(clientRequestId, tenderedCentavos, expectedAmountDueCentavos, null,
                    registerId);
        }
    }
}
