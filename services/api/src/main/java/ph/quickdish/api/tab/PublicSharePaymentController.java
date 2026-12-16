package ph.quickdish.api.tab;

import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.payment.PaymentCheckoutService;
import ph.quickdish.api.tab.TabStore.AuthorizedTab;

/**
 * Opening the hosted checkout for one share: {@code POST /api/public/v1/tabs/{publicId}/shares/{shareId}/payment}.
 *
 * <p>The route lives in this feature because its subject is a share, and it calls into the payment feature rather
 * than the other way round, so the direction of the dependency matches the one the design states.
 *
 * <p>Nothing about the tab changes when a session is created: only a verified PayMongo webhook marks a share paid,
 * and the bill closes when the paid shares sum to the plan's amount due. Repeated calls return the same provider
 * session, and the response is never cached.
 */
@RestController
class PublicSharePaymentController {

    private final TabService tabs;
    private final PaymentCheckoutService checkouts;

    PublicSharePaymentController(TabService tabs, PaymentCheckoutService checkouts) {
        this.tabs = tabs;
        this.checkouts = checkouts;
    }

    private static final String CURRENCY = "PHP";

    @PostMapping(path = "/api/public/v1/tabs/{publicId}/shares/{shareId}/payment")
    ResponseEntity<TabViews.ShareCheckoutStart> startPayment(@PathVariable String publicId,
            @PathVariable UUID shareId,
            @RequestHeader(name = "X-Tab-Token", required = false) String token) {
        AuthorizedTab tab = tabs.authorize(publicId, token).orElseThrow(TabRules::notFound);
        // A share of another tab is not this caller's to pay, and answers what an unknown one answers.
        tabs.shareOf(tab.tenantId(), shareId)
                .filter(tabId -> tabId.equals(tab.tabId()))
                .orElseThrow(TabRules::notFound);
        PaymentCheckoutService.TabShareCheckout started = checkouts.startShare(tab.tenantId(), shareId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new TabViews.ShareCheckoutStart(started.state(), started.shareId(), started.checkoutUrl(),
                        started.amountCentavos(), CURRENCY));
    }
}
