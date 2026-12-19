package ph.quickdish.api.ordering;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;

/** Reads payable order snapshots and atomically freezes the calculation before payment reservation. */
@Service
public class PayableOrderService {

    private final OrderRepository orders;
    private final OrderItemRepository items;
    private final OrderItemModifierRepository modifiers;
    private final JdbcClient jdbc;
    private final EntityManager entityManager;
    private final Clock clock;

    PayableOrderService(OrderRepository orders, OrderItemRepository items, OrderItemModifierRepository modifiers,
            JdbcClient jdbc, EntityManager entityManager, Clock clock) {
        this.orders = orders;
        this.items = items;
        this.modifiers = modifiers;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Optional<PayableOrder> find(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return orders.findByIdAndRestaurantId(orderId, tenant.value()).map(order -> payable(tenant, order));
    }

    /** Locks the order, requires a terminal calculation, and binds that snapshot before payment creation. */
    @Transactional
    public Optional<PayableOrder> freezeForPayment(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        return orders.lockByIdAndRestaurantId(orderId, tenant.value()).map(order -> {
            UUID snapshotId = order.getCurrentCalculationSnapshotId();
            if (snapshotId == null) {
                throw new ApiProblemException(HttpStatus.CONFLICT,
                        "This order does not have a final calculation.");
            }
            SnapshotState snapshot = snapshot(tenant, snapshotId);
            if (snapshot.provisional() || snapshot.claimStatus() == ClaimStatus.PENDING) {
                throw new ApiProblemException(HttpStatus.CONFLICT,
                        "The statutory discount claim is still waiting for verification.");
            }
            UUID frozen = order.getFrozenCalculationSnapshotId();
            if (frozen != null && !frozen.equals(snapshotId)) {
                throw new ApiProblemException(HttpStatus.CONFLICT, "This order's calculation changed after payment started.");
            }
            if (frozen == null) {
                int changed = jdbc.sql("""
                        update orders
                           set frozen_calculation_snapshot_id = :snapshot,
                               calculation_frozen_at = :now,
                               updated_at = :now
                         where restaurant_id = :tenant and id = :orderId
                           and frozen_calculation_snapshot_id is null
                           and current_calculation_snapshot_id = :snapshot
                        """)
                        .param("snapshot", snapshotId)
                        .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                        .param("tenant", tenant.value())
                        .param("orderId", orderId)
                        .update();
                if (changed != 1) {
                    throw new ApiProblemException(HttpStatus.CONFLICT,
                            "This order's calculation changed while payment started.");
                }
                // The freeze is written beside the entity, deliberately: it must not bump the order's version,
                // which is the token the console round-trips as expectedVersion. The managed copy therefore still
                // reads unfrozen, and a caller that freezes inside its own transaction — the cash tender does, so
                // the payment, the release and the audit row commit together — would have Hibernate flush that
                // stale copy over the freeze and be refused by the trigger that makes a frozen calculation
                // immutable. Re-reading the locked row here is what keeps the two in step.
                entityManager.refresh(order);
            }
            return payable(tenant, order);
        });
    }

    /**
     * The provider is sent the order's own lines only when they still add up to what the customer pays. As soon as
     * a merchant promotion, a statutory discount or a service charge makes the charged amount differ from the
     * catalog gross, the provider gets one aggregate line for the order instead, so the amount it charges always
     * reconciles. A service charge is in that list for the same reason the discounts are: it is a real part of the
     * bill that is not one of the dishes, and a line list that left it out would not add up.
     */
    private PayableOrder payable(TenantId tenant, Order order) {
        UUID orderId = order.getId();
        UUID snapshotId = order.getCurrentCalculationSnapshotId();
        SnapshotState snapshot = snapshotId == null ? null : snapshot(tenant, snapshotId);
        long serviceCharge = order.getServiceChargeCentavos();
        long amountDue = Math.addExact(order.getTotalCentavos(), serviceCharge);
        boolean aggregate = serviceCharge != 0 || (snapshot != null
                && (snapshot.claimId() != null || snapshot.grossCentavos() != snapshot.payableCentavos()));
        List<PayableOrder.Line> lines = aggregate
                ? List.of(new PayableOrder.Line("QuickDish order " + order.getOrderNumber(), null, amountDue, 1))
                : detailedLines(tenant, orderId, order.getTotalCentavos());
        return new PayableOrder(orderId, tenant, order.getPublicId(), order.getOrderNumber(), order.getStatus(),
                snapshotId, order.getTotalCentavos(),
                snapshot == null ? 0 : snapshot.merchantDiscountCentavos(), serviceCharge, lines);
    }

    private List<PayableOrder.Line> detailedLines(TenantId tenant, UUID orderId, long expectedTotal) {
        Map<UUID, List<String>> optionsByItem = new HashMap<>();
        for (OrderItemModifier modifier : modifiers.findByRestaurantIdAndOrderIdOrderByPositionAsc(
                tenant.value(), orderId)) {
            optionsByItem.computeIfAbsent(modifier.getOrderItemId(), id -> new ArrayList<>())
                    .add(modifier.getOptionName());
        }
        List<PayableOrder.Line> lines = new ArrayList<>();
        long sum = 0;
        for (OrderItem item : items.findByRestaurantIdAndOrderIdOrderByPositionAsc(tenant.value(), orderId)) {
            if (item.getLineTotalCentavos() % item.getQuantity() != 0) {
                throw new IllegalStateException("An order line total is not a whole number of units");
            }
            List<String> options = optionsByItem.getOrDefault(item.getId(), List.of());
            lines.add(new PayableOrder.Line(item.getProductName(),
                    options.isEmpty() ? null : options.stream().collect(Collectors.joining(", ")),
                    item.getLineTotalCentavos() / item.getQuantity(), item.getQuantity()));
            sum = Math.addExact(sum, item.getLineTotalCentavos());
        }
        if (sum != expectedTotal) {
            throw new IllegalStateException("The order lines do not add up to the order total");
        }
        return lines;
    }

    private SnapshotState snapshot(TenantId tenant, UUID snapshotId) {
        return jdbc.sql("""
                select claim_id, claim_status, provisional, gross_centavos, merchant_discount_centavos,
                       payable_centavos
                  from calculation_snapshots
                 where restaurant_id = :tenant and id = :snapshotId
                """)
                .param("tenant", tenant.value())
                .param("snapshotId", snapshotId)
                .query((row, number) -> new SnapshotState(row.getObject("claim_id", UUID.class),
                        ClaimStatus.from(row.getString("claim_status")), row.getBoolean("provisional"),
                        row.getLong("gross_centavos"), row.getLong("merchant_discount_centavos"),
                        row.getLong("payable_centavos")))
                .optional()
                .orElseThrow(() -> new IllegalStateException("The order's calculation snapshot is missing"));
    }

    private enum ClaimStatus {
        NONE,
        PENDING,
        VERIFIED,
        REJECTED,
        CANCELLED;

        static ClaimStatus from(String value) {
            return value == null ? NONE : valueOf(value);
        }
    }

    private record SnapshotState(UUID claimId, ClaimStatus claimStatus, boolean provisional,
            long grossCentavos, long merchantDiscountCentavos, long payableCentavos) {
    }
}
