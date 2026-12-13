package ph.quickdish.api.ordering;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.common.web.PublicRateLimitFilter;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.payment.CheckoutStart;
import ph.quickdish.api.payment.PaymentCheckoutService;
import ph.quickdish.api.tenant.OrderingAvailability;

/**
 * The customer's checkout: {@code POST /api/public/v1/tables/{scene}/checkout}. It is called by the customer BFF, which
 * keeps the returned order token in an HttpOnly cookie and sends the browser only the checkout URL.
 *
 * <p>The scene value alone selects the restaurant and table (see {@link SceneTokenService}); the body can carry no
 * restaurant, table or price. An unusable scene answers the same non-disclosing {@code 404} as the menu routes and is
 * reported to {@link PublicRateLimitFilter} the same way. The response carries the order token, so it is never cached.
 * A new order answers {@code 201}; a repeat of the same request ({@code clientRequestId} and content) answers
 * {@code 200} with the same order, token and checkout URL.
 */
@RestController
@RequestMapping("/api/public/v1/tables/{scene}")
class PublicCheckoutController {

    private static final String NOT_FOUND_DETAIL = "The requested resource was not found.";

    private final SceneTokenService scenes;
    private final PaymentCheckoutService checkouts;
    private final OrderingAvailability ordering;

    PublicCheckoutController(SceneTokenService scenes, PaymentCheckoutService checkouts,
            OrderingAvailability ordering) {
        this.scenes = scenes;
        this.checkouts = checkouts;
        this.ordering = ordering;
    }

    @PostMapping(path = "/checkout", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<CheckoutStart> checkout(@PathVariable String scene, @RequestBody CheckoutRequest request,
            HttpServletRequest http) {
        TableResolution table = resolve(scene, http);
        // A cheap refusal before the catalog is touched. The authoritative check is inside the checkout
        // transaction, under the lock it already holds on the restaurant row.
        ordering.requireAccepting(table.tenantId());
        PaymentCheckoutService.Started started = checkouts.start(request.toCommand(table));
        return ResponseEntity.status(started.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(started.checkout());
    }

    private TableResolution resolve(String scene, HttpServletRequest http) {
        var table = scenes.resolve(scene);
        if (table.isEmpty()) {
            PublicRateLimitFilter.recordSceneFailure(http);
            throw new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
        }
        PublicRateLimitFilter.recordSceneResolved(http);
        return table.get();
    }
}
