package ph.quickdish.api.payment;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.ordering.PublicOrderService;
import ph.quickdish.api.ordering.PublicOrderService.AuthorizedOrder;

/** Token-protected payment start after a statutory claim reaches a terminal decision. */
@RestController
@RequestMapping("/api/public/v1/orders")
class PublicPaymentStartController {

    private static final String TOKEN_HEADER = "X-Order-Token";
    private static final String NOT_FOUND = "The requested resource was not found.";

    private final PublicOrderService publicOrders;
    private final PaymentCheckoutService payments;

    PublicPaymentStartController(PublicOrderService publicOrders, PaymentCheckoutService payments) {
        this.publicOrders = publicOrders;
        this.payments = payments;
    }

    @PostMapping("/{publicId}/payment")
    ResponseEntity<CheckoutStart> start(@PathVariable String publicId,
            @RequestHeader(name = TOKEN_HEADER, required = false) String token) {
        AuthorizedOrder order = publicOrders.authorize(publicId, token)
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND));
        CheckoutStart started = payments.startExisting(order.tenantId(), order.orderId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(started);
    }
}
