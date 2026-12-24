package ph.quickdish.api.ordering;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.ordering.OrderAmendment.LockedOrder;
import ph.quickdish.api.ordering.OrderAmendment.StaffActionRecord;
import ph.quickdish.api.ordering.OrderAmendment.StaffActionRef;
import ph.quickdish.api.ordering.StaffOrderEntryViews.StaffOrderCorrection;
import ph.quickdish.api.ordering.StaffOrderEntryViews.StaffOrderCreated;

/**
 * Correcting a counter sale the customer has not paid for: the cashier keyed the wrong size, the customer changed
 * their mind at the till, a line was missed.
 *
 * <p>It is a <strong>cancel and recreate</strong>, never an edit. {@code order_items} is immutable by database
 * trigger ({@code order_items_immutable}), and that is the point: a sale's lines are what the customer was shown,
 * so a correction produces a second order that says what the customer is actually buying and leaves the first one
 * cancelled in the record. Paid history, kitchen history and issued receipts are therefore never rewritten, and
 * nothing here can rewrite them even by mistake.
 *
 * <p>One transaction does all of it, so the counter can never end up with both orders live or with neither:
 * <ol>
 *   <li>the original is locked and refused unless it is still {@code AWAITING_PAYMENT} and at the version the
 *       console read;</li>
 *   <li>it is cancelled through the shipped {@link OrderAmendment#cancel}, which puts its stock and its promotion
 *       holds back and cancels every board's unfinished work exactly as an ordinary cancel does;</li>
 *   <li>the successor is created through the shipped {@link StaffOrderEntryService#create}, so the corrected sale
 *       is priced by the same code that priced the original;</li>
 *   <li>{@code ORDER_CORRECTED} is recorded against the successor, naming the order it corrects.</li>
 * </ol>
 *
 * <p>The request key is the one the successor is created under, so a double-tapped Correct replays: the trail row
 * written in step 2 is read first, and the create path answers with the order it already made.
 */
@Service
public class StaffOrderCorrectionService {

    private static final Logger LOG = LoggerFactory.getLogger(StaffOrderCorrectionService.class);

    private final StaffOrderEntryService entry;
    private final OrderAmendment amendment;
    private final AuditTrail audit;
    private final Clock clock;

    StaffOrderCorrectionService(StaffOrderEntryService entry, OrderAmendment amendment, AuditTrail audit,
            Clock clock) {
        this.entry = entry;
        this.amendment = amendment;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} for a channel and table that disagree,
     *         {@code 404} when the restaurant has no such order, {@code 409 order-not-correctable} when the order
     *         is paid, cancelled or already on a kitchen board, {@code 409 order-changed} when the version moved,
     *         {@code 409 request-key-reused} when the key already corrected another order
     */
    @PreAuthorize("hasAuthority('PERM_ORDER_CREATE') and hasAuthority('PERM_ORDER_CANCEL_UNPAID')")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StaffOrderCorrection correct(UUID orderId, CorrectStaffOrderRequest request) {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(request, "request");
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();

        Optional<StaffActionRef> replay = amendment.findActionByClientRequestId(tenant,
                request.clientRequestId());
        if (replay.isPresent()) {
            if (!orderId.equals(replay.get().orderId())) {
                throw OrderRules.requestKeyReused();
            }
            // The original is already cancelled; the create path answers with the successor it already made.
            LockedOrder original = amendment.lockedState(tenant, orderId);
            StaffOrderCreated successor = entry.create(request.toEntryRequest());
            LOG.debug("Correction replayed orderNumber={}", original.orderNumber());
            return new StaffOrderCorrection(orderId, original.orderNumber(), successor);
        }

        LockedOrder original = amendment.lockedState(tenant, orderId);
        if (original.version() != request.expectedVersion()) {
            throw OrderRules.orderChanged();
        }
        if (original.status() != OrderStatus.AWAITING_PAYMENT) {
            LOG.info("Correction refused: the order is {}", original.status());
            throw OrderRules.orderNotCorrectable();
        }
        Instant now = clock.instant();
        amendment.cancel(tenant, orderId, request.expectedVersion(), now);
        amendment.recordAction(tenant, orderId, new StaffActionRecord(OrderAction.CANCEL_UNPAID,
                request.reasonCode(), request.note(), actor, null, request.clientRequestId(), now));

        StaffOrderCreated successor = entry.create(request.toEntryRequest());
        audit.record(AuditEvent.ORDER_CORRECTED, successor.orderId(), successor.orderNumber(),
                AuditDetails.of(AuditEvent.ORDER_CORRECTED)
                        .text("correctsOrderNumber", original.orderNumber())
                        .number("lineCount", request.items() == null ? 0 : request.items().size())
                        .centavos("payableCentavos", successor.payableCentavos())
                        .build(),
                request.clientRequestId(), null);
        LOG.info("Counter sale corrected correctedOrderNumber={} orderNumber={} reasonCode={}",
                original.orderNumber(), successor.orderNumber(), request.reasonCode());
        return new StaffOrderCorrection(orderId, original.orderNumber(), successor);
    }
}
