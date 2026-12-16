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
 * opens the tab itself, so the response carries the token for the rounds that follow.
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

    /** The round, with the tab session a first round mints. */
    record RoundResponse(UUID publicId, int roundSequence, java.time.Instant placedAt,
            ph.quickdish.api.ordering.OrderStatus status, String chairLabel, long netCentavos,
            String tabToken, UUID tabPublicId) {
    }

    @PostMapping(path = "/api/public/v1/tables/{scene}/rounds", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RoundResponse> addRound(@PathVariable String scene,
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
        TabViews.Tab tab = tabs.read(placed.tenantId(), placed.tabId());
        RoundResponse body = new RoundResponse(round.publicId(), round.roundSequence(), round.placedAt(),
                round.status(), table.chairLabel(), round.netCentavos(), placed.tabToken(), tab.publicId());
        return ResponseEntity.status(round.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(body);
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
