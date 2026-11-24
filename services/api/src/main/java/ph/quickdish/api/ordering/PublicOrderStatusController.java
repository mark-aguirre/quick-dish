package ph.quickdish.api.ordering;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The one unauthenticated order route: the customer reads their order's status with the order's public id in the path
 * and its access token in the {@code X-Order-Token} header. Every way of not holding the order (no header, malformed
 * or wrong token, another order's token, unknown or malformed id) answers the same {@code 404}, so the response never
 * says whether an order exists. The token is a header, not a URL part, so it stays out of logs and history. The
 * response is never cached.
 */
@RestController
@RequestMapping("/api/public/v1/orders")
class PublicOrderStatusController {

    static final String TOKEN_HEADER = "X-Order-Token";
    private static final String NOT_FOUND_DETAIL = "The requested resource was not found.";

    private final PublicOrderService orders;

    PublicOrderStatusController(PublicOrderService orders) {
        this.orders = orders;
    }

    @GetMapping("/{publicId}")
    ResponseEntity<PublicOrderView> status(@PathVariable String publicId,
            @RequestHeader(name = TOKEN_HEADER, required = false) String token) {
        PublicOrderView view = orders.find(publicId, token)
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }
}
