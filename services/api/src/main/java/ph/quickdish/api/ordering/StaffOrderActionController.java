package ph.quickdish.api.ordering;

import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ph.quickdish.api.ordering.StaffOrderViews.OrderDetail;
import ph.quickdish.api.payment.CancelOrderCommand;
import ph.quickdish.api.payment.OrderRefundViews;
import ph.quickdish.api.payment.RefundMode;
import ph.quickdish.api.payment.RefundOutcome;
import ph.quickdish.api.payment.RefundRequestCommand;
import ph.quickdish.api.payment.RefundService;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * Cancelling an order and refunding its payment, for restaurant administrators only. Transport only: the
 * restaurant and the staff member both come from the verified access token, never from a parameter or a body
 * field, and the work is the money side's, which this calls the same way the payment side already calls into this
 * feature.
 *
 * <p>The three success codes mean three different things and a console branches on them. A cancel answers
 * {@code 200} when nothing is left open and {@code 202} when the money leg is unfinished. A refund answers
 * {@code 200} on a replay of a caller key, {@code 201} when the provider has decided, and {@code 202} when no
 * decision has been heard yet. The {@code 201} carries no {@code Location}: a refund has no URL of its own, so the
 * header would point at a path that answers nothing.
 *
 * <p>Responses are never cached.
 */
@RestController
@RequestMapping("/api/staff/v1/orders")
class StaffOrderActionController {

    private final RefundService refunds;
    private final StaffOrderService orders;

    StaffOrderActionController(RefundService refunds, StaffOrderService orders) {
        this.refunds = refunds;
        this.orders = orders;
    }

    @PreAuthorize("hasAnyAuthority('PERM_ORDER_CANCEL_UNPAID', 'PERM_ORDER_CANCEL_PAID',"
            + " 'PERM_ORDER_CANCEL_PAID_VIA_OVERRIDE')")
    @PostMapping("/{orderId}/cancel")
    ResponseEntity<OrderDetail> cancel(@PathVariable UUID orderId, @Valid @RequestBody CancelRequest request) {
        RefundOutcome.Disposition disposition = refunds.cancelOrder(orderId,
                new CancelOrderCommand(request.clientRequestId(), request.expectedVersion(), request.reasonCode(),
                        request.note(), request.managerOverrideToken()));
        HttpStatus status = disposition == RefundOutcome.Disposition.ACCEPTED ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return noStore(status, orders.get(orderId));
    }

    @PreAuthorize("hasAnyAuthority('PERM_ORDER_REFUND', 'PERM_ORDER_REFUND_VIA_OVERRIDE')")
    @PostMapping("/{orderId}/refunds")
    ResponseEntity<OrderRefundViews.Refund> refund(@PathVariable UUID orderId,
            @Valid @RequestBody RefundBody request) {
        RefundOutcome outcome = refunds.createRefund(orderId, new RefundRequestCommand(request.clientRequestId(),
                request.expectedVersion(), request.reasonCode(), request.note(), request.mode(),
                request.amountCentavos(), request.lines() == null ? List.of()
                        : request.lines().stream().map(LineBody::toCommand).toList(),
                request.managerOverrideToken(), request.paymentId(), request.registerId()));
        return noStore(switch (outcome.disposition()) {
            case REPLAYED -> HttpStatus.OK;
            case DECIDED -> HttpStatus.CREATED;
            case ACCEPTED -> HttpStatus.ACCEPTED;
        }, outcome.refund());
    }

    /** Cancel this order. No amount can be named: a paid order is refunded in full. */
    record CancelRequest(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            long expectedVersion, OrderActionReason reasonCode, String note, String managerOverrideToken) {
    }

    /**
     * Refund a paid order. Which of the two optional fields is required is decided by {@code mode}.
     *
     * @param paymentId which tender of the bill to send back, for a bill settled by several. The contract has
     *        declared it since mixed tender arrived and the console sends it for a split bill; without it here
     *        the request did not bind at all, so a split bill could not be refunded through this route.
     */
    record RefundBody(@JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
            long expectedVersion, OrderActionReason reasonCode, String note, RefundMode mode, Long amountCentavos,
            List<LineBody> lines, String managerOverrideToken,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID paymentId,
            @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID registerId) {
    }

    /** Whole units of one of the order's own lines. */
    record LineBody(UUID orderItemId, int quantity) {

        RefundRequestCommand.Line toCommand() {
            return new RefundRequestCommand.Line(orderItemId, quantity);
        }
    }

    private static <T> ResponseEntity<T> noStore(HttpStatus status, T body) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }
}
