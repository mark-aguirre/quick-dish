package ph.quickdish.api.ordering;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.ordering.HeldCartViews.HeldCartPage;
import ph.quickdish.api.ordering.HeldCartViews.HeldCartView;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * Carts parked at the counter: {@code /api/staff/v1/held-carts}. Transport only — the restaurant and the staff
 * member both come from the verified access token, never from a body, which can carry no restaurant, no author
 * and no price.
 *
 * <p>A new cart answers {@code 201} and a repeat of the same {@code clientRequestId} answers {@code 200} with the
 * cart it already held. A discard answers {@code 204} the first time and on every replay, because a cart thrown
 * away twice is still one cart thrown away. Responses are never cached: a cart one terminal picked up must not be
 * served from another's cache.
 */
@RestController
@RequestMapping("/api/staff/v1/held-carts")
class StaffHeldCartController {

    private final StaffHeldCartService carts;

    StaffHeldCartController(StaffHeldCartService carts) {
        this.carts = carts;
    }

    @GetMapping
    ResponseEntity<HeldCartPage> list(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "" + StaffHeldCartService.DEFAULT_PAGE_SIZE) @Min(1)
            @Max(StaffHeldCartService.MAX_PAGE_SIZE) int size) {
        return noStore(HttpStatus.OK, carts.list(page, size));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<HeldCartView> hold(@RequestBody HoldCartRequest request) {
        HeldCartView held = carts.hold(request);
        return noStore(held.replayed() ? HttpStatus.OK : HttpStatus.CREATED, held);
    }

    @PostMapping(path = "/{cartId}/recall", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<HeldCartView> recall(@PathVariable UUID cartId, @RequestBody CartActRequest request) {
        return noStore(HttpStatus.OK, carts.recall(cartId, request.requireKey()));
    }

    @PostMapping(path = "/{cartId}/discard", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> discard(@PathVariable UUID cartId, @RequestBody CartActRequest request) {
        carts.discard(cartId, request.requireKey(), request.note());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    /**
     * Picking a cart back up or throwing it away. Neither names any content: the cart is the content. The note is
     * read only by the discard, where it is the cashier's own explanation on the row.
     */
    record CartActRequest(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            String note) {

        UUID requireKey() {
            if (clientRequestId == null) {
                throw OrderRules.invalid("clientRequestId is required.");
            }
            return clientRequestId;
        }
    }

    private static <T> ResponseEntity<T> noStore(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}
