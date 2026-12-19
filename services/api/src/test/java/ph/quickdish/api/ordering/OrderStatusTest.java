package ph.quickdish.api.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.common.tenant.TenantId;

class OrderStatusTest {

    @Test
    void theKitchenWorkflowUsesTwoActionsAndLegacyStatesCanComplete() {
        assertThat(OrderStatus.NEW.kitchenSuccessor()).contains(OrderStatus.PREPARING);
        assertThat(OrderStatus.ACCEPTED.kitchenSuccessor()).contains(OrderStatus.COMPLETED);
        assertThat(OrderStatus.PREPARING.kitchenSuccessor()).contains(OrderStatus.COMPLETED);
        assertThat(OrderStatus.READY.kitchenSuccessor()).contains(OrderStatus.COMPLETED);
        assertThat(OrderStatus.COMPLETED.kitchenSuccessor()).isEqualTo(Optional.empty());
        assertThat(OrderStatus.AWAITING_PAYMENT.kitchenSuccessor()).isEqualTo(Optional.empty());
        assertThat(OrderStatus.PAYMENT_FAILED.kitchenSuccessor()).isEqualTo(Optional.empty());
    }

    @Test
    void aCancelledOrderHasNoKitchenSuccessorAndIsNotOnTheBoard() {
        assertThat(OrderStatus.CANCELLED.kitchenSuccessor()).isEqualTo(Optional.empty());
        assertThat(OrderStatus.CANCELLED.isOnKitchenBoard()).isFalse();
        // It is also its own ending: a cancel of a cancelled order has nothing left to do.
        assertThat(OrderStatus.CANCELLED.isCancellable()).isFalse();
        assertThat(OrderStatus.COMPLETED.isCancellable()).isFalse();
        assertThat(OrderStatus.PAYMENT_FAILED.isCancellable()).isFalse();
    }

    @Test
    void everyStateTheBoardShowsAndEveryStateACancelMayActOnIsNamedOnce() {
        Set<OrderStatus> cancellable = EnumSet.noneOf(OrderStatus.class);
        for (OrderStatus status : OrderStatus.values()) {
            if (status.isCancellable()) {
                cancellable.add(status);
            }
        }
        assertThat(cancellable).containsExactlyInAnyOrder(OrderStatus.AWAITING_PAYMENT, OrderStatus.NEW,
                OrderStatus.ACCEPTED, OrderStatus.PREPARING, OrderStatus.READY);
    }

    @Test
    void theBoardShowsPaidUnfinishedOrdersOnly() {
        Set<OrderStatus> board = EnumSet.noneOf(OrderStatus.class);
        for (OrderStatus status : OrderStatus.values()) {
            if (status.isOnKitchenBoard()) {
                board.add(status);
            }
        }
        assertThat(board).containsExactlyInAnyOrder(
                OrderStatus.NEW, OrderStatus.ACCEPTED, OrderStatus.PREPARING, OrderStatus.READY);
    }

    @Test
    void anOrderRefusesEveryMoveExceptTheApprovedSuccessor() {
        Map<OrderStatus, OrderStatus> successors = Map.of(
                OrderStatus.NEW, OrderStatus.PREPARING,
                OrderStatus.ACCEPTED, OrderStatus.COMPLETED,
                OrderStatus.PREPARING, OrderStatus.COMPLETED,
                OrderStatus.READY, OrderStatus.COMPLETED);
        Instant now = Instant.parse("2026-03-23T02:00:00Z");
        for (OrderStatus from : OrderStatus.values()) {
            for (OrderStatus to : OrderStatus.values()) {
                Order order = Order.pending(new TenantId(UUID.randomUUID()), UUID.randomUUID(),
                        OrderChannel.DINE_IN_QR, null, UUID.randomUUID(),
                        "Table 1", UUID.randomUUID(), "Chair 01", "Casa", "20260323-0001",
                        now.atZone(java.time.ZoneOffset.UTC).toLocalDate(), 1000, 0,
                        UUID.randomUUID(), new byte[32], new byte[32],
                        new ph.quickdish.api.common.crypto.EncryptedValue(1, new byte[12], new byte[59]), now);
                walkTo(order, from, now);
                if (to == successors.get(from)) {
                    order.advanceTo(to, now);
                    assertThat(order.getStatus()).isEqualTo(to);
                } else {
                    assertThatThrownBy(() -> order.advanceTo(to, now)).isInstanceOf(IllegalStateException.class);
                    assertThat(order.getStatus()).isEqualTo(from);
                }
            }
        }
    }

    private static void walkTo(Order order, OrderStatus target, Instant now) {
        if (target == OrderStatus.AWAITING_PAYMENT) {
            return;
        }
        if (target == OrderStatus.PAYMENT_FAILED || target == OrderStatus.ACCEPTED || target == OrderStatus.READY
                || target == OrderStatus.CANCELLED) {
            // None of these is produced by the kitchen path: the first two and READY are legacy states, and a
            // cancel is a staff act. Direct assignment keeps every state's transition rules tested from it.
            org.springframework.test.util.ReflectionTestUtils.setField(order, "status", target);
            return;
        }
        order.releaseToKitchen(now);
        while (order.getStatus() != target) {
            order.advanceTo(order.getStatus().kitchenSuccessor().orElseThrow(), now);
        }
    }
}
