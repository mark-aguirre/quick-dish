package ph.quickdish.api.tab;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.common.web.PublicRateLimitFilter;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.ordering.CheckoutRequest;
import ph.quickdish.api.ordering.PlacedRound;

/**
 * Placing a round on the table's tab: {@code POST /api/public/v1/tables/{scene}/rounds}.
 *
 * <p>The body is the ordinary checkout body and carries no price, total, restaurant or table; every amount is
 * decided by the server from the catalog. The first round of a table may arrive with no {@code X-Tab-Token} and
 * opens the tab itself; the token for the rounds that follow comes from
 * {@code POST /api/public/v1/tables/{scene}/tab}, which is the one route that returns it.
 *
 * <p>The answer is the contract's {@code TabRound} and nothing besides: the same round the tab screen renders,
 * lines included, built from the tab's own view so the two can never state different amounts. It carries no tab
 * token, because a response schema that is {@code additionalProperties: false} forbids one and a bearer capability
 * does not belong in a body the BFF has no reason to read.
 *
 * <p>A new round answers {@code 201}; a repeat of the same request answers {@code 200} with the same round and
 * creates nothing, which is what makes a lost response safe to retry.
 */
@RestController
class PublicTabRoundController {

    private final SceneTokenService scenes;
    private final TabRoundService rounds;
    private final TabService tabs;

    PublicTabRoundController(SceneTokenService scenes, TabRoundService rounds, TabService tabs) {
        this.scenes = scenes;
        this.rounds = rounds;
        this.tabs = tabs;
    }

    @PostMapping(path = "/api/public/v1/tables/{scene}/rounds", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TabViews.Round> addRound(@PathVariable String scene,
            @RequestHeader(name = "X-Tab-Token", required = false) String token,
            @RequestBody CheckoutRequest request, HttpServletRequest http) {
        TableResolution table = resolve(scene, http);
        // A token that names another table's bill is refused rather than ignored: the diner would otherwise be
        // adding food to a tab they are not sitting at. An absent token is the first round of this table.
        UUID expectedTabId = token == null ? null
                : tabs.authorizeByToken(token).map(TabStore.AuthorizedTab::tabId)
                        .orElseThrow(TabRules::notFound);
        TabRoundService.Placed placed = rounds.addRound(table, expectedTabId, request.toCommand(table));
        PlacedRound round = placed.round();
        return ResponseEntity.status(round.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(placedRound(placed, round));
    }

    /**
     * The placed round as the contract states it, taken from the tab's own view rather than rebuilt here, so the
     * round this route answers and the one the tab screen renders are the same document with the same lines.
     */
    private TabViews.Round placedRound(TabRoundService.Placed placed, PlacedRound round) {
        TabViews.Tab tab = tabs.read(placed.tenantId(), placed.tabId());
        return tab.rounds().stream()
                .filter(view -> view.publicId().equals(round.publicId()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("A placed round is missing from its own tab"));
    }

    private TableResolution resolve(String scene, HttpServletRequest http) {
        var table = scenes.resolve(scene);
        if (table.isEmpty()) {
            PublicRateLimitFilter.recordSceneFailure(http);
            throw TabRules.notFound();
        }
        PublicRateLimitFilter.recordSceneResolved(http);
        return table.get();
    }
}
