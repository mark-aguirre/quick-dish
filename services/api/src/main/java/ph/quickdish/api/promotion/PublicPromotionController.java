package ph.quickdish.api.promotion;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Optional;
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
import ph.quickdish.api.promotion.PromotionQuoteRequests.QuoteRequest;
import ph.quickdish.api.promotion.PromotionQuoteViews.QuoteView;
import ph.quickdish.api.tenant.OrderingAvailability;

/**
 * The diner's price preview: {@code POST /api/public/v1/tables/{scene}/quote}.
 *
 * <p>The scene value alone selects the restaurant and table, exactly as on the menu and checkout routes; the body
 * can carry no restaurant, table, price or promotion identity. An unusable scene answers the same non-disclosing
 * {@code 404} and is reported to {@link PublicRateLimitFilter} the same way.
 *
 * <p>A quote changes nothing: it creates no order, no payment, no reservation and no usage count, and it holds no
 * promotion for the diner. Checkout prices and evaluates again, so a deal that ends in between is simply not
 * applied there. The answer depends on the current time and is never cached.
 *
 * <p>The body may name a statutory claim <strong>type</strong>, which is answered with what each of the two
 * lawful options would cost. That is an intent, not a claim: no name, no ID type and no ID reference are
 * accepted here, no claim is created and nothing is stored. The comparison is advisory, and checkout decides
 * again from the order's own rows.
 */
@RestController
@RequestMapping("/api/public/v1/tables/{scene}")
class PublicPromotionController {

    private static final String NOT_FOUND_DETAIL = "The requested resource was not found.";

    private final SceneTokenService scenes;
    private final PromotionQueryService promotions;
    private final OrderingAvailability ordering;

    PublicPromotionController(SceneTokenService scenes, PromotionQueryService promotions,
            OrderingAvailability ordering) {
        this.scenes = scenes;
        this.promotions = promotions;
        this.ordering = ordering;
    }

    @PostMapping(path = "/quote", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<QuoteView> quote(@PathVariable String scene, @Valid @RequestBody QuoteRequest request,
            HttpServletRequest http) {
        TableResolution table = resolve(scene, http);
        // A quote creates nothing, so an unlocked read is enough; checkout is the authoritative gate.
        ordering.requireAccepting(table.tenantId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(promotions.quote(table, request));
    }

    private TableResolution resolve(String scene, HttpServletRequest http) {
        Optional<TableResolution> table = scenes.resolve(scene);
        if (table.isEmpty()) {
            PublicRateLimitFilter.recordSceneFailure(http);
            throw new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
        }
        PublicRateLimitFilter.recordSceneResolved(http);
        return table.get();
    }
}
