package ph.quickdish.api.tab;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.payment.OrderRefundViews;
import ph.quickdish.api.payment.RefundMode;
import ph.quickdish.api.payment.RefundOutcome;
import ph.quickdish.api.payment.RefundRequestCommand;
import ph.quickdish.api.payment.RefundService;
import ph.quickdish.api.receipt.ReceiptService;
import ph.quickdish.api.receipt.ReceiptViews.PrintView;
import ph.quickdish.api.receipt.ReceiptViews.StaffReceiptView;
import ph.quickdish.api.tab.TabRequests.CloseTabRequest;
import ph.quickdish.api.tab.TabRequests.CreateSplitRequest;
import ph.quickdish.api.tab.TabRequests.MoveTabRequest;
import ph.quickdish.api.tab.TabRequests.OpenTabRequest;
import ph.quickdish.api.tab.TabRequests.StaffRoundRequest;
import ph.quickdish.api.tab.TabRequests.VoidShareRequest;

/**
 * The restaurant console's tab routes. Every one of them names the permission it needs, stated three times: the
 * chain's {@code /api/staff/v1/tabs/**} matchers, this class, and the services behind it. Reading, opening,
 * adding a round, preparing the bill, closing and moving are counter work and reach {@code CASHIER}; voiding and
 * refunding a share also admit the manager-override form. Kitchen staff have no access at all, not even read. The
 * method annotation is what covers the share receipt, which is served from {@code ReceiptService} directly and so
 * has no service-level check of its own.
 *
 * <p>The restaurant is taken only from the access token, so another restaurant's tab id gets the same {@code 404}
 * an unknown one gets. No response carries the tab token, a scene token, a provider session id, a checkout URL or
 * a claim holder's name; the staff receipt is where a claimant's name is read. Nothing here is cached.
 */
@RestController
@RequestMapping("/api/staff/v1/tabs")
class StaffTabController {

    private static final int MAX_PAGE_SIZE = 100;

    private final StaffTabService tabs;
    private final RefundService refunds;
    private final ReceiptService receipts;

    StaffTabController(StaffTabService tabs, RefundService refunds, ReceiptService receipts) {
        this.tabs = tabs;
        this.refunds = refunds;
        this.receipts = receipts;
    }

    /** One page of tabs, newest first. An absent status lists the open and settling ones. */
    @PreAuthorize("hasAuthority('PERM_TAB_READ')")
    @GetMapping
    ResponseEntity<TabViews.StaffTabPage> list(
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "status", required = false) TabStatus status) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw TabRules.invalid("page must be 0 or more and size between 1 and %d.".formatted(MAX_PAGE_SIZE));
        }
        return noStore(tabs.list(status, page, size));
    }

    @PreAuthorize("hasAuthority('PERM_TAB_READ')")
    @GetMapping("/{tabId}")
    ResponseEntity<TabViews.StaffTabDetail> read(@PathVariable UUID tabId) {
        return noStore(tabs.read(tabId));
    }

    /**
     * Opens a table's tab, or joins the one it already has. {@code 201} for a tab this request opened and
     * {@code 200} for one it joined or replayed, so the console can say which happened without guessing.
     */
    @PreAuthorize("hasAuthority('PERM_TAB_OPEN')")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TabViews.StaffTabDetail> openTab(@Valid @RequestBody OpenTabRequest request) {
        return act(tabs.openTab(request));
    }

    /**
     * Adds one staff-keyed round to this tab. It reaches the kitchen immediately and takes no money; the money is
     * taken from the shares once the bill is split.
     */
    @PreAuthorize("hasAuthority('PERM_ORDER_CREATE')")
    @PostMapping(path = "/{tabId}/rounds", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TabViews.StaffTabDetail> addRound(@PathVariable UUID tabId,
            @Valid @RequestBody StaffRoundRequest request) {
        return act(tabs.addRound(tabId, request));
    }

    /** Prepares this tab's split plan, with at most one Senior or PWD claim attached to one of its shares. */
    @PreAuthorize("hasAuthority('PERM_TAB_SPLIT_CREATE')")
    @PostMapping(path = "/{tabId}/splits", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TabViews.StaffTabDetail> createSplit(@PathVariable UUID tabId,
            @Valid @RequestBody CreateSplitRequest request) {
        return act(tabs.createSplit(tabId, request));
    }

    @PreAuthorize("hasAuthority('PERM_TAB_CLOSE')")
    @PostMapping(path = "/{tabId}/close", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TabViews.StaffTabDetail> close(@PathVariable UUID tabId,
            @Valid @RequestBody CloseTabRequest request) {
        return noStore(tabs.close(tabId, request));
    }

    @PreAuthorize("hasAuthority('PERM_TAB_MOVE')")
    @PostMapping(path = "/{tabId}/move", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TabViews.StaffTabDetail> move(@PathVariable UUID tabId,
            @Valid @RequestBody MoveTabRequest request) {
        return noStore(tabs.move(tabId, request));
    }

    @PreAuthorize("hasAnyAuthority('PERM_TAB_SHARE_VOID', 'PERM_TAB_SHARE_VOID_VIA_OVERRIDE')")
    @PostMapping(path = "/{tabId}/shares/{shareId}/void", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TabViews.StaffTabDetail> voidShare(@PathVariable UUID tabId, @PathVariable UUID shareId,
            @Valid @RequestBody VoidShareRequest request) {
        return noStore(tabs.voidShare(tabId, shareId, request));
    }

    /**
     * Refunds a paid share. The three success codes are the order path's: {@code 200} on a replay of the same
     * key, {@code 201} when the provider decided, and {@code 202} when no decision has been heard yet and the
     * refund stands as requested for the reconciliation pass to finish.
     */
    @PreAuthorize("hasAnyAuthority('PERM_TAB_SHARE_REFUND', 'PERM_TAB_SHARE_REFUND_VIA_OVERRIDE')")
    @PostMapping(path = "/{tabId}/shares/{shareId}/refunds", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<OrderRefundViews.Refund> refundShare(@PathVariable UUID tabId, @PathVariable UUID shareId,
            @Valid @RequestBody RefundBody request) {
        RefundOutcome outcome = refunds.createShareRefund(tabId, shareId,
                new RefundRequestCommand(request.clientRequestId(), request.expectedVersion(),
                        request.reasonCode(), request.note(), request.mode(), request.amountCentavos(),
                        request.lines() == null ? java.util.List.of()
                                : request.lines().stream().map(LineBody::toCommand).toList(),
                        request.managerOverrideToken(), request.paymentId(), request.registerId()));
        HttpStatus status = switch (outcome.disposition()) {
            case REPLAYED -> HttpStatus.OK;
            case DECIDED -> HttpStatus.CREATED;
            case ACCEPTED -> HttpStatus.ACCEPTED;
        };
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(outcome.refund());
    }

    /**
     * The staff copy of a paid share's receipt, issued by the first read from either side. The {@code tabId} is
     * enforced rather than decorative: a share paired with another of the restaurant's tabs answers the same
     * {@code 404} an unknown share answers, as the diner's route already does.
     */
    @PreAuthorize("hasAuthority('PERM_RECEIPT_READ')")
    @GetMapping("/{tabId}/shares/{shareId}/receipt")
    ResponseEntity<StaffReceiptView> shareReceipt(@PathVariable UUID tabId, @PathVariable UUID shareId) {
        tabs.requireShareOfTab(tabId, shareId);
        return noStore(receipts.forStaffShare(shareId));
    }

    /**
     * Records a print of a paid share's receipt. It closes the gap that an order's receipt has had a print trail
     * since {@code V28} while a share's receipt had none: a share receipt is an ordinary receipt row, so it is
     * recorded the same way, and the print is recorded before anything is printed, so an unrecorded print never
     * happened. No {@code Location} header: a print has no URL of its own, and the receipt's own GET lists them.
     */
    @PreAuthorize("hasAuthority('PERM_RECEIPT_REPRINT')")
    @PostMapping("/{tabId}/shares/{shareId}/receipt/prints")
    ResponseEntity<PrintView> recordSharePrint(@PathVariable UUID tabId, @PathVariable UUID shareId) {
        tabs.requireShareOfTab(tabId, shareId);
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(receipts.recordSharePrint(shareId));
    }

    /**
     * Refund a paid share. It is the same body the order route takes, with {@code expectedVersion} read from the
     * share rather than from an order.
     */
    /**
     * @param paymentId which tender of this share to send back, for a share settled by several. The order path
     *        takes the same field, and for the same reason: the contract declares it and the console sends it.
     */
    record RefundBody(UUID clientRequestId, long expectedVersion, OrderActionReason reasonCode, String note,
            RefundMode mode, Long amountCentavos, java.util.List<LineBody> lines, String managerOverrideToken,
            UUID paymentId, UUID registerId) {
    }

    record LineBody(UUID orderItemId, int quantity) {

        RefundRequestCommand.Line toCommand() {
            return new RefundRequestCommand.Line(orderItemId, quantity);
        }
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    /** {@code 201} for work this request did, {@code 200} for a repeat that found it already done. */
    private static ResponseEntity<TabViews.StaffTabDetail> act(StaffTabService.TabAct performed) {
        return ResponseEntity.status(performed.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore())
                .body(performed.detail());
    }
}
