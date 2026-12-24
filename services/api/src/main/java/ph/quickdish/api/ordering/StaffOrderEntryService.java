package ph.quickdish.api.ordering;

import java.time.Clock;
import java.util.Objects;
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
import ph.quickdish.api.diningtable.ServicePointService;
import ph.quickdish.api.diningtable.ServicePointService.ServicePoint;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.ServiceCharge;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.discount.StatutoryDiscountService.ClaimView;
import ph.quickdish.api.discount.StatutoryDiscountService.CurrentCalculation;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.ordering.StaffOrderEntryViews.StaffOrderCreated;
import ph.quickdish.api.payment.CheckoutStart;
import ph.quickdish.api.payment.SettlementLedger;

/**
 * An order entered at the counter. It is the diner's checkout transaction with a channel and an author on it, and
 * deliberately nothing else: the prices, the bundle expansion, the promotion evaluation and reservation, the
 * statutory calculation, the lower-payable-wins selection, the VAT treatment, the stock reservation, the daily
 * order number, the immutable line snapshots and the first timeline entry are all {@link CheckoutService#start}.
 * A counter order of a cart is therefore priced exactly as a QR order of the same cart, which is the one thing
 * this phase could not afford to get wrong.
 *
 * <p>Three things are its own:
 * <ol>
 *   <li>the place: a {@code DINE_IN_STAFF} order names an active table of this restaurant, and a {@code TAKEOUT}
 *       order is sold at the restaurant's counter service point, created on first use inside this transaction;</li>
 *   <li>a statutory claim the cashier entered is <strong>verified in this same transaction</strong>, because they
 *       are holding the identification, which is what verification means — an unverified claim would otherwise
 *       stall the tender behind an administrator, since a payment cannot be taken while a claim is pending;</li>
 *   <li>the act is recorded as {@code ORDER_CREATED_BY_STAFF}.</li>
 * </ol>
 *
 * <p>The order is created {@code AWAITING_PAYMENT} and the kitchen cannot see it yet. Nothing here writes money.
 */
@Service
public class StaffOrderEntryService {

    private static final Logger LOG = LoggerFactory.getLogger(StaffOrderEntryService.class);

    private final CheckoutService checkouts;
    private final ServicePointService servicePoints;
    private final StatutoryDiscountService discounts;
    private final SettlementLedger settlements;
    private final AuditTrail audit;
    private final Clock clock;

    StaffOrderEntryService(CheckoutService checkouts, ServicePointService servicePoints,
            StatutoryDiscountService discounts, SettlementLedger settlements, AuditTrail audit, Clock clock) {
        this.checkouts = checkouts;
        this.servicePoints = servicePoints;
        this.discounts = discounts;
        this.settlements = settlements;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} for a channel and table that disagree or
     *         a cart that breaks a group's limits, {@code 404} when the table is unknown, inactive, another
     *         restaurant's or the counter itself, {@code 409} for a reused request key, a sold-out product or a
     *         dine-in order at a tab restaurant, {@code 422} for an unlawful discount preference, {@code 423}
     *         while ordering is paused
     * @throws ph.quickdish.api.common.web.ServiceUnavailableException {@code 503} when the counter service point
     *         could not be labelled
     */
    @PreAuthorize("hasAuthority('PERM_ORDER_CREATE')")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StaffOrderCreated create(StaffOrderEntryRequest request) {
        Objects.requireNonNull(request, "request");
        OrderChannel channel = request.requireStaffChannel();
        TenantId tenant = TenantContext.requireTenantId();
        UUID actor = CurrentStaff.current().userId();
        ServicePoint place = channel.namesATable()
                ? servicePoints.diningTable(tenant, request.tableId()).orElseThrow(OrderRules::tableUnavailable)
                : servicePoints.counterFor(tenant);

        // The resolution is a plain record of where the sale happens: no scene token is involved and none is
        // minted. Only its restaurant is read when the cart is priced; the table's own facts are re-read under
        // the lock the checkout transaction takes.
        TableResolution resolution = new TableResolution(tenant, place.tableId(), place.label(), null, null, true,
                null, null);
        StartCheckoutCommand diner = request.toCheckoutRequest().toCommand(resolution);
        StartCheckoutCommand command = new StartCheckoutCommand(diner.table(), diner.clientRequestId(),
                diner.items(), diner.statutoryClaim(), diner.promoCode(), diner.bundles(), channel, actor);

        PendingCheckout pending = checkouts.start(command);
        StatutoryClaimStatus claimStatus = decideClaim(tenant, pending, actor);
        CurrentCalculation calculation = discounts.findCurrentCalculation(tenant, pending.orderId())
                .orElseThrow(() -> new IllegalStateException("A just-created order has no calculation"));

        int rate = pending.serviceChargeRateBasisPoints();
        long payable = calculation.calculation().payableCentavos();
        long serviceCharge = ServiceCharge.on(payable, rate);
        // What this sale owes, frozen now rather than at checkout: a counter claim is decided a few lines above,
        // in this same transaction, so the amount the cashier will take a tender against is only final here. The
        // insert is idempotent, so the row the checkout already opened for an unclaimed sale wins and this is a
        // read.
        settlements.openForOrder(tenant, pending.orderId(), Math.addExact(payable, serviceCharge),
                clock.instant());
        audit.record(AuditEvent.ORDER_CREATED_BY_STAFF, pending.orderId(), pending.orderNumber(),
                AuditDetails.of(AuditEvent.ORDER_CREATED_BY_STAFF)
                        .text("channel", channel.name())
                        .number("lineCount", command.items() == null ? 0 : command.items().lines().size())
                        .centavos("payableCentavos", payable)
                        .centavos("serviceChargeCentavos", serviceCharge)
                        .build(),
                command.clientRequestId(), null);
        LOG.info("Staff order entered orderNumber={} channel={} payableCentavos={} serviceChargeCentavos={} "
                        + "claimStatus={} replayed={}", pending.orderNumber(), channel, payable, serviceCharge,
                claimStatus, pending.replayed());
        return new StaffOrderCreated(pending.orderId(), pending.orderNumber(), pending.status(), channel,
                place.label(), payable, serviceCharge, Math.addExact(payable, serviceCharge),
                CheckoutStart.Calculation.from(calculation.calculation(), calculation.selection(), rate),
                claimStatus, pending.replayed());
    }

    /**
     * Verifies the claim the cashier entered, in this same transaction and with them recorded as the staff member
     * who decided it. A claim that is already decided — which is what a replayed request finds — is left exactly
     * as it is, so a repeat decides nothing a second time.
     *
     * @return where the claim stands now, or null for an order that carries none
     */
    private StatutoryClaimStatus decideClaim(TenantId tenant, PendingCheckout pending, UUID actor) {
        if (pending.claimStatus() != StatutoryClaimStatus.PENDING) {
            return pending.claimStatus();
        }
        ClaimView claim = discounts.findForOrder(tenant, pending.orderId())
                .orElseThrow(() -> new IllegalStateException("A claimed order has no claim"));
        ClaimView decided = discounts.verify(tenant, claim.claimId(), claim.version(), actor);
        audit.record(AuditEvent.DISCOUNT_CLAIM_VERIFIED, decided.claimId(), null,
                AuditDetails.of(AuditEvent.DISCOUNT_CLAIM_VERIFIED)
                        .text("claimType", decided.type().name())
                        .centavos("discountCentavos", decided.calculation().discountCentavos())
                        .build());
        return decided.status();
    }
}
