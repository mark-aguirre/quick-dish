package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ph.quickdish.api.common.web.TooManyRequestsException;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.payment.RefundOutcome.Disposition;

/**
 * The two money-action caps at and over their boundary: how many actions one order may carry all time, and how
 * many one restaurant may take in a rolling hour. Both are counted from the order's own action trail rather than
 * from memory, so they are per restaurant rather than per process.
 */
class RefundRateCapTest {

    private static final int PER_ORDER = 10;
    private static final int PER_RESTAURANT = 60;

    // --------------------------------------------------------------------------------- the per-order cap

    @ParameterizedTest
    @ValueSource(longs = {0, 1, 9})
    void aRefundIsAllowedWhileTheOrderIsBelowItsCap(long actionsOnThisOrder) {
        try (RefundServiceHarness harness = harness()) {
            harness.stubActionCounts(actionsOnThisOrder, 0);

            assertThat(harness.refund(fullRefund()).disposition())
                    .isEqualTo(Disposition.DECIDED);
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {PER_ORDER, PER_ORDER + 1, 500})
    void aRefundIsRefusedAtAndOverThePerOrderCap(long actionsOnThisOrder) {
        try (RefundServiceHarness harness = harness()) {
            harness.stubActionCounts(actionsOnThisOrder, 0);

            TooManyRequestsException refusal = (TooManyRequestsException) assertThatThrownBy(
                    () -> harness.refund(fullRefund()))
                    .isInstanceOf(TooManyRequestsException.class).actual();

            assertThat(refusal.problemCode()).isEqualTo("refund-rate-limited");
            assertThat(refusal.responseHeaders().getFirst("Retry-After")).isEqualTo("300");
            verify(harness.refunds, never()).saveAndFlush(any());
            verify(harness.gateway, never()).createRefund(any());
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {PER_ORDER, PER_ORDER + 1, 500})
    void aCancelIsStillAllowedAtAndOverThePerOrderCap(long actionsOnThisOrder) {
        try (RefundServiceHarness harness = harness()) {
            // Otherwise a live ticket would sit on the kitchen board that no staff action can remove.
            harness.stubActionCounts(actionsOnThisOrder, 0);

            assertThat(harness.cancel(cancel()))
                    .isEqualTo(Disposition.DECIDED);
            verify(harness.orders).cancel(eq(RefundServiceHarness.TENANT), eq(RefundServiceHarness.ORDER_ID),
                    eq(3L), any());
        }
    }

    // ---------------------------------------------------------------------------- the per-restaurant cap

    @ParameterizedTest
    @ValueSource(longs = {0, 1, 59})
    void bothOperationsAreAllowedWhileTheRestaurantIsBelowItsHourlyCap(long actionsInWindow) {
        try (RefundServiceHarness harness = harness()) {
            harness.stubActionCounts(0, actionsInWindow);

            assertThat(harness.refund(fullRefund()).disposition())
                    .isEqualTo(Disposition.DECIDED);
        }
        try (RefundServiceHarness harness = harness()) {
            harness.stubActionCounts(0, actionsInWindow);

            assertThat(harness.cancel(cancel()))
                    .isEqualTo(Disposition.DECIDED);
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {PER_RESTAURANT, PER_RESTAURANT + 1, 5_000})
    void bothOperationsAreRefusedAtAndOverTheHourlyCap(long actionsInWindow) {
        try (RefundServiceHarness harness = harness()) {
            harness.stubActionCounts(0, actionsInWindow);

            assertThat(((TooManyRequestsException) assertThatThrownBy(
                    () -> harness.refund(fullRefund()))
                    .isInstanceOf(TooManyRequestsException.class).actual()).problemCode())
                    .isEqualTo("refund-rate-limited");
            assertThat(((TooManyRequestsException) assertThatThrownBy(
                    () -> harness.cancel(cancel()))
                    .isInstanceOf(TooManyRequestsException.class).actual()).problemCode())
                    .isEqualTo("refund-rate-limited");
            verify(harness.orders, never()).cancel(any(), any(), org.mockito.ArgumentMatchers.anyLong(), any());
            verify(harness.refunds, never()).saveAndFlush(any());
        }
    }

    // --------------------------------------------------------------------------------- what the cap says

    @Test
    void aCapRefusalNamesNeitherTheCapNorHowMuchIsLeftNorAnyOtherOrder() {
        try (RefundServiceHarness harness = harness()) {
            harness.stubActionCounts(PER_ORDER, PER_RESTAURANT);

            TooManyRequestsException refusal = (TooManyRequestsException) assertThatThrownBy(
                    () -> harness.refund(fullRefund()))
                    .isInstanceOf(TooManyRequestsException.class).actual();

            assertThat(refusal.getMessage()).isEqualTo("That's too many refunds for now. Try again later.");
            assertThat(refusal.getMessage()).doesNotContain(Integer.toString(PER_ORDER))
                    .doesNotContain(Integer.toString(PER_RESTAURANT))
                    .doesNotContain(RefundServiceHarness.ORDER_ID.toString());
        }
    }

    @Test
    void aConfiguredCapOfZeroOrLessStopsTheBoot() {
        assertThatThrownBy(() -> RefundFixtures.withCaps(0, PER_ORDER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.refund.caps.per-restaurant-per-hour");
        assertThatThrownBy(() -> RefundFixtures.withCaps(PER_RESTAURANT, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("quickdish.refund.caps.per-order");
    }

    @Test
    void aTighterConfiguredCapBitesEarlier() {
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable(
                RefundFixtures.withCaps(5, 2))) {
            harness.stubActionCounts(2, 0);

            assertThatThrownBy(() -> harness.refund(fullRefund()))
                    .isInstanceOf(TooManyRequestsException.class);
        }
        try (RefundServiceHarness harness = RefundServiceHarness.paidAndRefundable(
                RefundFixtures.withCaps(5, 2))) {
            harness.stubActionCounts(1, 0);

            assertThat(harness.refund(fullRefund()).disposition())
                    .isEqualTo(Disposition.DECIDED);
        }
    }

    @Test
    void theProductionDefaultsAreTheOnesTheDesignStates() {
        assertThat(RefundFixtures.properties().caps().perOrder()).isEqualTo(PER_ORDER);
        assertThat(RefundFixtures.properties().caps().perRestaurantPerHour()).isEqualTo(PER_RESTAURANT);
        assertThat(RefundProperties.Caps.defaults()).isEqualTo(new RefundProperties.Caps(60, 10));
    }

    private static RefundServiceHarness harness() {
        return RefundServiceHarness.paidAndRefundable(RefundFixtures.withCaps(PER_RESTAURANT, PER_ORDER));
    }

    private static CancelOrderCommand cancel() {
        return new CancelOrderCommand(UUID.randomUUID(), 3, OrderActionReason.ITEM_UNAVAILABLE, null);
    }

    private static RefundRequestCommand fullRefund() {
        return new RefundRequestCommand(UUID.randomUUID(), 3, OrderActionReason.WRONG_ORDER, null,
                RefundMode.FULL, null, List.of());
    }
}
