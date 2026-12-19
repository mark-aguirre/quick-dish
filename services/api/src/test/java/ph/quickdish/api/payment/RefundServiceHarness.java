package ph.quickdish.api.payment;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.StatutoryCalculation;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.ordering.OrderAmendment;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.promotion.PromotionReservationService;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * One {@link RefundService} wired to mocks, for the two rules that are about the service rather than about any one
 * of its collaborators: which eligibility gates refuse a cancel and which only drop its money leg, and the two
 * money-action caps. No Spring context and no database; the transaction template runs its callback directly.
 *
 * <p>The fixture is a paid, refundable order that passes every gate, so a test makes exactly one thing wrong and
 * the refusal it sees is that one thing.
 */
final class RefundServiceHarness implements AutoCloseable {

    static final TenantId TENANT = new TenantId(UUID.fromString("11111111-1111-4111-8111-111111111111"));
    static final UUID ORDER_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");
    static final UUID PAYMENT_ID = UUID.fromString("33333333-3333-4333-8333-333333333333");
    static final UUID ACTOR = UUID.fromString("44444444-4444-4444-8444-444444444444");
    static final UUID SNAPSHOT_ID = UUID.fromString("55555555-5555-4555-8555-555555555555");
    static final UUID REFUND_ID = UUID.fromString("66666666-6666-4666-8666-666666666666");
    static final UUID LINE_ID = UUID.fromString("77777777-7777-4777-8777-777777777777");
    static final String PROVIDER_PAYMENT_ID = "pay_AbCdEf1234567890";
    static final long PAID_CENTAVOS = 56_000;
    static final Instant PAID_AT = Instant.parse("2026-03-23T11:30:00Z");
    static final Instant NOW = Instant.parse("2026-03-23T12:00:00Z");

    final RefundRepository refunds = mock(RefundRepository.class);
    final RefundStore store = mock(RefundStore.class);
    final RefundLineQuery lines = mock(RefundLineQuery.class);
    final OrderRefundQuery refundQuery = mock(OrderRefundQuery.class);
    final PaymentRepository payments = mock(PaymentRepository.class);
    final PaymentGateway gateway = mock(PaymentGateway.class);
    final PaymentExpiryService expiry = mock(PaymentExpiryService.class);
    final OrderAmendment orders = mock(OrderAmendment.class);
    final StatutoryDiscountService calculations = mock(StatutoryDiscountService.class);
    final PromotionReservationService reservations = mock(PromotionReservationService.class);
    final ph.quickdish.api.tab.TabQuery tabQuery = mock(ph.quickdish.api.tab.TabQuery.class);
    final ph.quickdish.api.tab.TabActions tabActions = mock(ph.quickdish.api.tab.TabActions.class);
    final ph.quickdish.api.tab.TabPaymentRelease tabRelease = mock(ph.quickdish.api.tab.TabPaymentRelease.class);
    final QuickDishMetrics metrics = mock(QuickDishMetrics.class);
    final ph.quickdish.api.identity.OverrideService overrides =
            mock(ph.quickdish.api.identity.OverrideService.class);
    final ph.quickdish.api.shift.OpenShiftLookup openShifts =
            mock(ph.quickdish.api.shift.OpenShiftLookup.class);
    final ph.quickdish.api.audit.AuditTrail audit = mock(ph.quickdish.api.audit.AuditTrail.class);
    final Payment payment = mock(Payment.class);
    final Refund written = mock(Refund.class);
    final RefundService service;

    private RefundServiceHarness(RefundProperties properties) {
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        this.service = new RefundService(refunds, store, lines, refundQuery, payments, gateway,
                new PaymentProperties(PaymentEnvironment.TEST, PaymentProperties.PayMongo.of(
                        "https://api.paymongo.com", java.time.Duration.ofSeconds(3),
                        java.time.Duration.ofSeconds(10)), PaymentProperties.Reservation.defaults(),
                        PaymentProperties.Fake.none()),
                properties, new RefundPolicy(properties), expiry, orders, calculations, reservations, tabQuery,
                tabActions, tabRelease, metrics, overrides, openShifts, audit,
                transactionManager, Clock.fixed(NOW, ZoneOffset.UTC));
        // Every cash refund asks for the open drawer first; a provider refund never does.
        when(openShifts.requireOpen(any())).thenReturn(
                new ph.quickdish.api.shift.ShiftRef(UUID.fromString("88888888-8888-4888-8888-888888888888")));
    }

    /** A harness whose order passes every eligibility gate. */
    static RefundServiceHarness paidAndRefundable() {
        return paidAndRefundable(RefundFixtures.properties());
    }

    static RefundServiceHarness paidAndRefundable(RefundProperties properties) {
        RefundServiceHarness harness = new RefundServiceHarness(properties);
        harness.authenticate();
        harness.stubPayment(PaymentStatus.PAID, PROVIDER_PAYMENT_ID, null, PaymentEnvironment.TEST, "card");
        harness.stubOrder(OrderStatus.NEW, 3);
        harness.stubCounters(PAID_CENTAVOS, 0, 0);
        harness.stubServiceCharge(0, 0);
        harness.stubActionCounts(0, 0);
        when(harness.store.hasWaitingRefund(TENANT, PAYMENT_ID)).thenReturn(false);
        when(harness.store.establishedMode(TENANT, PAYMENT_ID)).thenReturn(Optional.empty());
        when(harness.store.chainHeadSnapshotId(TENANT, PAYMENT_ID)).thenReturn(Optional.of(SNAPSHOT_ID));
        when(harness.store.soldLines(TENANT, ORDER_ID)).thenReturn(List.of(
                new RefundStore.SoldLine(LINE_ID, "Pork sisig", 2, 50_000)));
        when(harness.lines.refundableQuantities(TENANT, ORDER_ID)).thenReturn(Map.of(LINE_ID, 2));
        when(harness.orders.findActionByClientRequestId(eq(TENANT), any())).thenReturn(Optional.empty());
        when(harness.calculations.findCurrentCalculation(TENANT, ORDER_ID)).thenReturn(Optional.of(
                new StatutoryDiscountService.CurrentCalculation(SNAPSHOT_ID, null, false,
                        new StatutoryCalculation(PAID_CENTAVOS, 0, 0, 0, 0, PAID_CENTAVOS, PAID_CENTAVOS),
                        null)));
        when(harness.calculations.recordRefundRemainder(eq(TENANT), eq(ORDER_ID), any(), any(), any(), any()))
                .thenAnswer(call -> new StatutoryDiscountService.RefundRemainder(UUID.randomUUID(),
                        PAID_CENTAVOS, PAID_CENTAVOS, 0, 0, 0));
        when(harness.written.getId()).thenReturn(REFUND_ID);
        when(harness.written.getAmountCentavos()).thenReturn(PAID_CENTAVOS);
        when(harness.written.getPaymentId()).thenReturn(PAYMENT_ID);
        when(harness.written.getStatus()).thenReturn(RefundStatus.REQUESTED);
        when(harness.refunds.saveAndFlush(any())).thenReturn(harness.written);
        when(harness.refunds.lockByRestaurantIdAndId(TENANT.value(), REFUND_ID))
                .thenReturn(Optional.of(harness.written));
        when(harness.payments.lockByRestaurantIdAndId(TENANT.value(), PAYMENT_ID))
                .thenReturn(Optional.of(harness.payment));
        when(harness.gateway.createRefund(any())).thenAnswer(call -> new ProviderRefund(
                "ref_AbCdEf1234567890", RefundStatus.SUCCEEDED,
                ((CreateRefundCommand) call.getArgument(0)).amountCentavos(), null));
        harness.stubViews(PAID_CENTAVOS, 0);
        return harness;
    }

    void stubPayment(PaymentStatus status, String providerPaymentId, String reconciliationCode,
            PaymentEnvironment environment, String method) {
        when(payment.getId()).thenReturn(PAYMENT_ID);
        when(payment.getStatus()).thenReturn(status);
        when(payment.getProviderPaymentId()).thenReturn(providerPaymentId);
        when(payment.getReconciliationCode()).thenReturn(reconciliationCode);
        when(payment.getEnvironment()).thenReturn(environment);
        when(payment.getPaymentMethod()).thenReturn(method);
        when(payment.getPaidAt()).thenReturn(PAID_AT);
        when(payment.getProvider()).thenReturn("PAYMONGO");
        when(payments.lockByRestaurantIdAndOrderId(TENANT.value(), ORDER_ID)).thenReturn(Optional.of(payment));
        when(payments.findByRestaurantIdAndOrderId(TENANT.value(), ORDER_ID)).thenReturn(Optional.of(payment));
    }

    /** The order as its row lock reports it. */
    void stubOrder(OrderStatus status, long version) {
        when(orders.lockedState(TENANT, ORDER_ID))
                .thenReturn(new OrderAmendment.LockedOrder(status, version, "20260323-0007"));
    }

    void stubCounters(long amountCentavos, long refundedCentavos, long pendingCentavos) {
        when(store.counters(TENANT, PAYMENT_ID))
                .thenReturn(new RefundStore.Counters(amountCentavos, refundedCentavos, pendingCentavos));
    }

    /**
     * The order's service charge, which every priced refund reads. These gate tests are about the gates, so the
     * default is a restaurant that charges none; a test about the charge itself stubs its own state.
     */
    void stubServiceCharge(long chargedCentavos, long refundedCentavos) {
        when(store.serviceCharge(TENANT, ORDER_ID))
                .thenReturn(new RefundStore.ServiceChargeState(chargedCentavos, refundedCentavos));
    }

    void stubActionCounts(long forThisOrder, long forThisRestaurantInWindow) {
        when(orders.actionCounts(eq(TENANT), eq(ORDER_ID), any()))
                .thenReturn(new OrderAmendment.ActionCounts(forThisOrder, forThisRestaurantInWindow));
    }

    /** The refund list and totals the response is read back from. */
    void stubViews(long refundableCentavos, long refundedCentavos) {
        when(refundQuery.totalsForOrder(TENANT, ORDER_ID)).thenReturn(new OrderRefundViews.Totals(
                RefundState.of(PAID_CENTAVOS, refundedCentavos, 0), refundedCentavos, refundableCentavos, 0,
                null));
        when(refundQuery.refundsForOrder(TENANT, ORDER_ID)).thenReturn(List.of(
                new OrderRefundViews.Refund(REFUND_ID, ORDER_ID, PAYMENT_ID, RefundMode.FULL,
                        RefundStatus.SUCCEEDED, ph.quickdish.api.ordering.OrderActionReason.WRONG_ORDER, null,
                        PAID_CENTAVOS, PAID_CENTAVOS, 0, 0, 0, 0, "PHP", List.of(), null, null, null, ACTOR,
                        "Ana Reyes", NOW, NOW, NOW, NOW)));
    }

    /** The order's own numbers after a cancel whose money leg was dropped. */
    void stubCancelPublishes(long owedCentavos) {
        stubViews(owedCentavos, 0);
    }

    /** A cancel with the tenant bound the way the JWT filter binds it for a real request. */
    RefundOutcome.Disposition cancel(CancelOrderCommand command) {
        return ph.quickdish.api.common.tenant.TenantContext.runAs(TENANT,
                () -> service.cancelOrder(ORDER_ID, command));
    }

    /** A refund with the tenant bound the way the JWT filter binds it for a real request. */
    RefundOutcome refund(RefundRequestCommand command) {
        return ph.quickdish.api.common.tenant.TenantContext.runAs(TENANT,
                () -> service.createRefund(ORDER_ID, command));
    }

    void authenticate() {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "HS256")
                .claim("sub", ACTOR.toString())
                .claim(JwtService.CLAIM_RESTAURANT_ID, TENANT.value().toString())
                .claim(JwtService.CLAIM_ROLES, List.of("ADMIN"))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }

    @Override
    public void close() {
        SecurityContextHolder.clearContext();
    }
}
