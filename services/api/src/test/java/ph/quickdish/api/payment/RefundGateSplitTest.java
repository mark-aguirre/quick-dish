package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.ordering.OrderAction;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.ordering.OrderAmendment;
import ph.quickdish.api.ordering.OrderRules;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.payment.RefundOutcome.Disposition;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * §3.3's split, rule by rule: a fulfilment gate refuses the whole of a cancel and writes nothing, while a money
 * gate drops only the cancel's money leg so the order is still cancelled, the kitchen still stops and the
 * remaining amount stays owed and visible. Both groups refuse the whole of {@code createOrderRefund}, because
 * there the money <em>is</em> the request.
 *
 * <p>A rule added later has to choose one of the two groups, which is what this test makes it do (D47).
 */
class RefundGateSplitTest {

    // ----------------------------------------------------------------------------------- fulfilment gates

    @Test
    void rule1AnOrderThisRestaurantDoesNotHaveRefusesBothOperations() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            // The same 404 an unknown id gets, which is what keeps one restaurant from probing another's orders.
            when(harness.orders.lockedState(RefundServiceHarness.TENANT, RefundServiceHarness.ORDER_ID))
                    .thenThrow(new ApiProblemException(org.springframework.http.HttpStatus.NOT_FOUND,
                            "Order not found."));

            assertThat(refundRefusal(harness)).isEqualTo("NOT_FOUND");
            assertThat(cancelRefusal(harness)).isEqualTo("NOT_FOUND");
            assertNothingWasWritten(harness);
        }
    }

    @Test
    void rule2AVersionThatMovedRefusesBothOperations() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            harness.stubOrder(OrderStatus.NEW, 9);

            assertThat(refundRefusal(harness)).isEqualTo("order-changed");
            assertThat(cancelRefusal(harness)).isEqualTo("order-changed");
            assertNothingWasWritten(harness);
        }
    }

    @Test
    void rule3ACancelledOrderWithNothingOwedRefusesBothOperationsWithItsOwnCode() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            harness.stubOrder(OrderStatus.CANCELLED, 3);
            harness.stubCounters(RefundServiceHarness.PAID_CENTAVOS, RefundServiceHarness.PAID_CENTAVOS, 0);

            // A refund says the order is cancelled; a second cancel reaches the status check instead.
            assertThat(refundRefusal(harness)).isEqualTo("order-cancelled");
            assertThat(cancelRefusal(harness)).isEqualTo("order-not-cancellable");
            assertNothingWasWritten(harness);
        }
    }

    @Test
    void theStatusCheckOfSection31RefusesTheWholeCancelOfACompletedOrderWhileARefundIsStillAllowed() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            harness.stubOrder(OrderStatus.COMPLETED, 3);

            assertThat(cancelRefusal(harness)).isEqualTo("order-not-cancellable");
            verify(harness.orders, never()).cancel(any(), any(), anyLong(), any());
            // The food was handed over, but the money can still go back.
            assertThat(harness.refund(fullRefund()).disposition())
                    .isEqualTo(Disposition.DECIDED);
        }
    }

    @Test
    void rule10TheRestaurantCapRefusesTheWholeCancelWhileThePerOrderCapNeverReachesIt() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            harness.stubActionCounts(10, 60);

            assertThat(refundRefusal(harness)).isEqualTo("refund-rate-limited");
            assertThat(cancelRefusal(harness)).isEqualTo("refund-rate-limited");
            assertNothingWasWritten(harness);
        }

        try (RefundServiceHarness onlyPerOrder = RefundServiceHarness.paidAndRefundable()) {
            // An order that reached the per-order cap must still be cancellable, or a live ticket would sit on
            // the kitchen board that no staff action can remove.
            onlyPerOrder.stubActionCounts(10, 1);

            assertThat(refundRefusal(onlyPerOrder)).isEqualTo("refund-rate-limited");
            assertThat(onlyPerOrder.cancel(cancel()))
                    .isNotNull();
            verify(onlyPerOrder.orders).cancel(eq(RefundServiceHarness.TENANT),
                    eq(RefundServiceHarness.ORDER_ID), eq(3L), any());
        }
    }

    // ---------------------------------------------------------------------------------------- money gates

    @Test
    void rule4APaymentWithNoProviderIdDropsTheCancelsMoneyLegAndLeavesTheAmountOwed() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            harness.stubPayment(PaymentStatus.PAID, null, null, PaymentEnvironment.TEST, "card");

            assertThat(refundRefusal(harness)).isEqualTo("refund-unavailable");
            assertTheMoneyLegWasDroppedAndTheOrderCancelled(harness);
        }
    }

    @Test
    void rule4APaymentRefundedOutsideQuickDishDropsTheCancelsMoneyLeg() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            harness.stubPayment(PaymentStatus.PAID, RefundServiceHarness.PROVIDER_PAYMENT_ID, "EXTERNAL_REFUND",
                    PaymentEnvironment.TEST, "card");

            assertThat(refundRefusal(harness)).isEqualTo("refund-unavailable");
            assertTheMoneyLegWasDroppedAndTheOrderCancelled(harness);
        }
    }

    @Test
    void rule4APaymentOfTheOtherEnvironmentDropsTheCancelsMoneyLeg() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            harness.stubPayment(PaymentStatus.PAID, RefundServiceHarness.PROVIDER_PAYMENT_ID, null,
                    PaymentEnvironment.LIVE, "card");

            assertThat(refundRefusal(harness)).isEqualTo("refund-unavailable");
            assertTheMoneyLegWasDroppedAndTheOrderCancelled(harness);
        }
    }

    @Test
    void rule5APaymentOutsideItsWindowDropsTheCancelsMoneyLeg() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            when(harness.payment.getPaidAt()).thenReturn(RefundServiceHarness.NOW.minus(Duration.ofDays(400)));

            assertThat(refundRefusal(harness)).isEqualTo("refund-window-closed");
            assertTheMoneyLegWasDroppedAndTheOrderCancelled(harness);
        }
    }

    @Test
    void rule6AMethodThatCannotBeRefundedDropsTheCancelsMoneyLeg() {
        RefundProperties properties = RefundFixtures.withMethods(java.util.Map.of("card",
                new RefundProperties.Method(Duration.ofDays(60), false, true, true)));
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable(properties)) {
            assertThat(refundRefusal(harness)).isEqualTo("refund-not-supported-for-method");
            assertTheMoneyLegWasDroppedAndTheOrderCancelled(harness);
        }
    }

    @Test
    void rule6ThePartialRuleRefusesARefundAndCanNeverReachACancel() {
        RefundProperties properties = RefundFixtures.withMethods(java.util.Map.of("card",
                new RefundProperties.Method(Duration.ofDays(60), true, false, true)));
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable(properties)) {
            // A partial refund is refused for the method.
            assertThat(refusalCodeOf(() -> harness.refund(amountRefund(10_000)))).isEqualTo("partial-refund-not-supported-for-method");
            // A cancel is always a full refund, so the rule does not apply to it at all.
            assertThat(harness.cancel(cancel()))
                    .isEqualTo(Disposition.DECIDED);
            verify(harness.gateway).createRefund(any());
        }
    }

    @Test
    void rule7ARefundAlreadyInFlightDropsTheCancelsMoneyLeg() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            when(harness.store.hasWaitingRefund(RefundServiceHarness.TENANT, RefundServiceHarness.PAYMENT_ID))
                    .thenReturn(true);

            assertThat(refundRefusal(harness)).isEqualTo("refund-in-progress");
            assertTheMoneyLegWasDroppedAndTheOrderCancelled(harness);
        }
    }

    @Test
    void rule9TheArithmeticCeilingDropsTheCancelsMoneyLeg() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            when(harness.calculations.findCurrentCalculation(RefundServiceHarness.TENANT,
                    RefundServiceHarness.ORDER_ID))
                    .thenReturn(Optional.of(new ph.quickdish.api.discount.StatutoryDiscountService
                            .CurrentCalculation(RefundServiceHarness.SNAPSHOT_ID, null, false,
                            new ph.quickdish.api.discount.StatutoryCalculation(
                                    RefundProperties.ABSOLUTE_AMOUNT_BOUND + 1, 0, 0, 0, 0,
                                    RefundProperties.ABSOLUTE_AMOUNT_BOUND + 1,
                                    RefundProperties.ABSOLUTE_AMOUNT_BOUND + 1), null)));

            assertThat(refundRefusal(harness)).isEqualTo("refund-order-too-large");
            assertTheMoneyLegWasDroppedAndTheOrderCancelled(harness);
        }
    }

    @Test
    void rule9TheLowerBoundDropsTheCancelsMoneyLegForASubPesoResidue() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            harness.stubCounters(RefundServiceHarness.PAID_CENTAVOS, RefundServiceHarness.PAID_CENTAVOS - 60, 0);
            when(harness.calculations.recordRefundRemainder(eq(RefundServiceHarness.TENANT),
                    eq(RefundServiceHarness.ORDER_ID), any(), any(), any(), any()))
                    .thenReturn(new ph.quickdish.api.discount.StatutoryDiscountService.RefundRemainder(
                            UUID.randomUUID(), 60, 60, 0, 0, 0));

            assertThat(refundRefusal(harness)).isEqualTo("refund-below-provider-minimum");
            assertTheMoneyLegWasDroppedAndTheOrderCancelled(harness);
        }
    }

    // ------------------------------------------------------------------------------- the two refund-only rules

    @Test
    void rule8TheModeRuleRefusesARefundAndNeverAppliesToACancel() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            when(harness.store.establishedMode(RefundServiceHarness.TENANT, RefundServiceHarness.PAYMENT_ID))
                    .thenReturn(Optional.of(RefundMode.LINES));

            assertThat(refusalCodeOf(() -> harness.refund(amountRefund(10_000)))).isEqualTo("refund-mode-conflict");
            // FULL conflicts with no mode, so a cancel is unaffected.
            assertThat(harness.cancel(cancel()))
                    .isEqualTo(Disposition.DECIDED);
        }
    }

    @Test
    void rule9sUpperBoundOnTheAmountIsAlwaysARefusalBecauseItIsTheRequestItself() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            harness.stubCounters(RefundServiceHarness.PAID_CENTAVOS, RefundServiceHarness.PAID_CENTAVOS - 100, 0);
            when(harness.calculations.recordRefundRemainder(eq(RefundServiceHarness.TENANT),
                    eq(RefundServiceHarness.ORDER_ID), any(), any(), any(), any()))
                    .thenReturn(new ph.quickdish.api.discount.StatutoryDiscountService.RefundRemainder(
                            UUID.randomUUID(), 50_000, 50_000, 0, 0, 0));

            ApiProblemException refusal = (ApiProblemException) assertThatThrownBy(
                    () -> harness.refund(amountRefund(50_000)))
                    .isInstanceOf(ApiProblemException.class).actual();

            assertThat(refusal.problemCode()).isEqualTo("refund-exceeds-refundable");
            // The one number a refusal may state is the caller's own refundable amount.
            assertThat(refusal.getMessage()).contains("\u20b11.00");
        }
    }

    // ----------------------------------------------------------------------------------- the control case

    @Test
    void anOrderThatPassesEveryGateIsRefundedAndCancelledWithItsMoneyLegIntact() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            assertThat(harness.refund(fullRefund()).disposition())
                    .isEqualTo(Disposition.DECIDED);
            verify(harness.gateway).createRefund(any());
        }

        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable()) {
            assertThat(harness.cancel(cancel()))
                    .isEqualTo(Disposition.DECIDED);
            verify(harness.orders).cancel(eq(RefundServiceHarness.TENANT), eq(RefundServiceHarness.ORDER_ID),
                    eq(3L), any());
            verify(harness.reservations).reverse(eq(RefundServiceHarness.TENANT),
                    eq(RefundServiceHarness.ORDER_ID), any());
            verify(harness.gateway).createRefund(any());
        }
    }

    // ------------------------------------------------------------------------------------------- helpers

    private static void assertTheMoneyLegWasDroppedAndTheOrderCancelled(RefundServiceHarness harness) {
        harness.stubCancelPublishes(RefundServiceHarness.PAID_CENTAVOS);

        Disposition disposition = harness.cancel(cancel());

        // The cook has stopped, the capacity is back, the act is on the trail, and the money is still owed.
        assertThat(disposition).isEqualTo(Disposition.ACCEPTED);
        verify(harness.orders).cancel(eq(RefundServiceHarness.TENANT), eq(RefundServiceHarness.ORDER_ID), eq(3L),
                any());
        verify(harness.reservations).reverse(eq(RefundServiceHarness.TENANT), eq(RefundServiceHarness.ORDER_ID),
                any());
        verify(harness.orders).recordAction(eq(RefundServiceHarness.TENANT), eq(RefundServiceHarness.ORDER_ID),
                org.mockito.ArgumentMatchers.argThat(action -> action.action() == OrderAction.CANCEL_PAID
                        && action.refundId() == null));
        verify(harness.refunds, never()).saveAndFlush(any());
        verify(harness.gateway, never()).createRefund(any());
    }

    private static void assertNothingWasWritten(RefundServiceHarness harness) {
        verify(harness.orders, never()).cancel(any(), any(), anyLong(), any());
        verify(harness.orders, never()).recordAction(any(), any(), any());
        verify(harness.refunds, never()).saveAndFlush(any());
        verify(harness.gateway, never()).createRefund(any());
    }

    private static String refundRefusal(RefundServiceHarness harness) {
        return refusalCodeOf(() -> harness.refund(fullRefund()));
    }

    private static String cancelRefusal(RefundServiceHarness harness) {
        return refusalCodeOf(() -> harness.cancel(cancel()));
    }

    private static String refusalCodeOf(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        return refusalOf((ApiProblemException) assertThatThrownBy(call)
                .isInstanceOf(ApiProblemException.class).actual());
    }

    private static String refusalOf(ApiProblemException refusal) {
        return refusal.problemCode() == null ? refusal.status().name() : refusal.problemCode();
    }

    private static CancelOrderCommand cancel() {
        return new CancelOrderCommand(UUID.randomUUID(), 3, OrderActionReason.ITEM_UNAVAILABLE, null);
    }

    private static RefundRequestCommand fullRefund() {
        return new RefundRequestCommand(UUID.randomUUID(), 3, OrderActionReason.WRONG_ORDER, null,
                RefundMode.FULL, null, List.of());
    }

    private static RefundRequestCommand amountRefund(long amountCentavos) {
        return new RefundRequestCommand(UUID.randomUUID(), 3, OrderActionReason.WRONG_ORDER, null,
                RefundMode.AMOUNT, amountCentavos, List.of());
    }
}
