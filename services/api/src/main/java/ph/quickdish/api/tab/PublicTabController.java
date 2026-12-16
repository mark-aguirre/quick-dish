package ph.quickdish.api.tab;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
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
import ph.quickdish.api.receipt.ReceiptService;
import ph.quickdish.api.receipt.ReceiptViews.ReceiptView;
import ph.quickdish.api.tab.TabRequests.CreateSplitRequest;
import ph.quickdish.api.tab.TabStore.AuthorizedTab;

/**
 * The diner's tab routes. They are called by the customer BFF, which keeps the tab token in an HttpOnly cookie and
 * sends the browser only the tab's public id.
 *
 * <p>There is no staff authentication on any of them: physical presence at the table is the authorisation model and
 * the chair's scene token is the proof of it, exactly as for the menu and checkout. The token the opening call
 * returns is then the capability for every later read, in the same shape the order access token already has.
 *
 * <p>Every failure to hold a tab answers the same {@code 404} — a missing, malformed or wrong token, another tab's
 * token, an unknown tab and a malformed id alike — so no route ever reveals whether a tab exists. Nothing here is
 * ever cached, because the responses carry a capability and a running total.
 */
@RestController
class PublicTabController {

    private final SceneTokenService scenes;
    private final TabService tabs;
    private final TabSplitService splits;
    private final ReceiptService receipts;

    PublicTabController(SceneTokenService scenes, TabService tabs, TabSplitService splits,
            ReceiptService receipts) {
        this.scenes = scenes;
        this.tabs = tabs;
        this.splits = splits;
        this.receipts = receipts;
    }

    /**
     * Opens this table's tab, or joins the one already open. Repeating it is always safe: it returns the same tab
     * and the same token, which is what makes a lost response recoverable without minting a second capability.
     */
    @PostMapping(path = "/api/public/v1/tables/{scene}/tab")
    ResponseEntity<TabViews.TabSession> openOrJoin(@PathVariable String scene, HttpServletRequest http) {
        TableResolution table = resolve(scene, http);
        TabService.Opened opened = tabs.openOrJoin(table);
        return noStore(new TabViews.TabSession(opened.tabToken(),
                tabs.read(opened.tenantId(), opened.tabId())));
    }

    /** The whole tab in one read, which is why this feature adds no streaming surface of its own. */
    @org.springframework.web.bind.annotation.GetMapping(path = "/api/public/v1/tabs/{publicId}")
    ResponseEntity<TabViews.Tab> read(@PathVariable String publicId,
            @RequestHeader(name = "X-Tab-Token", required = false) String token) {
        AuthorizedTab tab = authorize(publicId, token);
        return noStore(tabs.read(tab.tenantId(), tab.tabId()));
    }

    /**
     * Splits the bill and fixes what each share owes. A repeat of the same key and content answers {@code 200}
     * with the plan it already created; a new plan answers {@code 201}.
     */
    @PostMapping(path = "/api/public/v1/tabs/{publicId}/splits", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TabViews.Split> createSplit(@PathVariable String publicId,
            @RequestHeader(name = "X-Tab-Token", required = false) String token,
            @Valid @RequestBody CreateSplitRequest request) {
        AuthorizedTab tab = authorize(publicId, token);
        TabSplitService.Created created = splits.create(tab.tenantId(), tab.tabId(), request);
        return ResponseEntity.status(created.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(created.split());
    }

    /** Cancels the plan and reopens the tab for more rounds. A plan already cancelled answers the same. */
    @PostMapping(path = "/api/public/v1/tabs/{publicId}/splits/{splitId}/cancel")
    ResponseEntity<Void> cancelSplit(@PathVariable String publicId, @PathVariable UUID splitId,
            @RequestHeader(name = "X-Tab-Token", required = false) String token) {
        AuthorizedTab tab = authorize(publicId, token);
        splits.cancel(tab.tenantId(), tab.tabId(), splitId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    /**
     * The receipt of one paid share, issued by this first read. It never carries the claim holder's name: a tab
     * token is a bearer capability, so the public copy withholds what the staff copy shows.
     */
    @org.springframework.web.bind.annotation.GetMapping(
            path = "/api/public/v1/tabs/{publicId}/shares/{shareId}/receipt")
    ResponseEntity<ReceiptView> shareReceipt(@PathVariable String publicId, @PathVariable UUID shareId,
            @RequestHeader(name = "X-Tab-Token", required = false) String token) {
        AuthorizedTab tab = authorize(publicId, token);
        requireShareOfTab(tab, shareId);
        return noStore(receipts.forShare(tab.tenantId(), shareId));
    }

    private AuthorizedTab authorize(String publicId, String token) {
        return tabs.authorize(publicId, token).orElseThrow(TabRules::notFound);
    }

    /** A share of another tab is not this caller's to read, and answers exactly what an unknown one answers. */
    private void requireShareOfTab(AuthorizedTab tab, UUID shareId) {
        tabs.shareOf(tab.tenantId(), shareId)
                .filter(tabId -> tabId.equals(tab.tabId()))
                .orElseThrow(TabRules::notFound);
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

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
