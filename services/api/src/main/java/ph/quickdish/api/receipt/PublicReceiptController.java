package ph.quickdish.api.receipt;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.receipt.ReceiptViews.ReceiptView;

/**
 * The diner's receipt. No staff authentication: the same token capability that guards order status guards the
 * receipt, with the order's public id in the path and its access token in the {@code X-Order-Token} header. Every
 * way of not holding the order answers the same {@code 404}, so the response never says whether an order exists,
 * and the response is never cached.
 *
 * <p>Reading it is what issues it, which allocates the number; reading it again returns the same document.
 */
@RestController
@RequestMapping("/api/public/v1/orders")
class PublicReceiptController {

    static final String TOKEN_HEADER = "X-Order-Token";

    private final ReceiptService receipts;

    PublicReceiptController(ReceiptService receipts) {
        this.receipts = receipts;
    }

    @GetMapping("/{publicId}/receipt")
    ResponseEntity<ReceiptView> receipt(@PathVariable String publicId,
            @RequestHeader(name = TOKEN_HEADER, required = false) String token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(receipts.forDiner(publicId, token));
    }
}
