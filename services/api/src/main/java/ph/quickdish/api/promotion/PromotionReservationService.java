package ph.quickdish.api.promotion;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The redemption count and budget a limited campaign has left, and who is holding it.
 *
 * <p>A promoted checkout {@link #reserve(TenantId, UUID, List, Instant) reserves} its capacity in the transaction
 * that creates the order and its promotion applications, before any payment provider is called. The reservation is
 * taken against reserved plus redeemed capacity, under a row lock per promotion taken in promotion-id order, so two
 * checkouts competing for the last redemption or the last budget centavo produce exactly one winner and the loser's
 * whole order rolls back. A quote reserves nothing.
 *
 * <p>A hold lasts {@link #HOLD}. It becomes {@code REDEEMED} when the order is really paid, through
 * {@link #redeem(TenantId, UUID, Instant)} in the same transaction that releases the order to the kitchen, so a
 * repeated provider webhook cannot count a redemption twice. It is {@link #release(TenantId, UUID, ReleaseReason,
 * Instant) released} only after the payment side has confirmed that the unpaid session can never be paid; until
 * then the capacity stays held, because releasing it while a customer can still pay would oversubscribe the
 * campaign.
 *
 * <p>A campaign the merchant left unlimited still gets a row, so the ledger of what every promoted order received
 * is complete, but the row holds no capacity and no limit is checked for it.
 */
@Service
public class PromotionReservationService {

    /** How long one checkout holds the redemption count and budget it needs. */
    public static final Duration HOLD = Duration.ofMinutes(30);

    private static final Logger LOG = LoggerFactory.getLogger(PromotionReservationService.class);

    private final JdbcClient jdbc;

    PromotionReservationService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Why capacity went back to the campaign. */
    public enum ReleaseReason {
        /** The hold lapsed and the payment side confirmed the order's checkout can no longer be paid. */
        EXPIRED,
        /** The statutory benefit was selected instead, so this campaign's discount was never granted. */
        SUPERSEDED,
        /** A member of staff cancelled the order before it was ever paid. */
        CANCELLED,
        /** The order was refunded in full, so the deal it received was annulled. */
        REFUNDED
    }

    /**
     * One promotion an order received, as the capacity side needs it.
     *
     * @param applicationId the immutable application row the reservation belongs to
     */
    public record ReservedPromotion(UUID promotionId, int revisionNumber, UUID applicationId,
            long discountCentavos) {

        public ReservedPromotion {
            Objects.requireNonNull(promotionId, "promotionId");
            Objects.requireNonNull(applicationId, "applicationId");
            if (revisionNumber < 1 || discountCentavos <= 0) {
                throw new IllegalArgumentException("A reserved promotion needs a revision and a positive discount");
            }
        }
    }

    /** One order whose hold has lapsed and whose checkout the expiry pass has leased. */
    public record DueOrder(TenantId tenant, UUID orderId) {

        public DueOrder {
            Objects.requireNonNull(tenant, "tenant");
            Objects.requireNonNull(orderId, "orderId");
        }
    }

    /**
     * What one campaign has taken up: the holds of checkouts in flight and the redemptions of paid orders, kept
     * apart so a merchant never reads a hold as a sale.
     */
    public record PromotionUsage(long reservedRedemptions, long reservedDiscountCentavos, long redeemedRedemptions,
            long redeemedDiscountCentavos) {

        /** A campaign nothing has used yet. */
        public static PromotionUsage none() {
            return new PromotionUsage(0, 0, 0, 0);
        }

        /**
         * True when one of the configured limits has no room left at all, counting live holds as used. This is the
         * same reading of a limit that hides a campaign from the menu and a quote.
         */
        public boolean exhausted(Long maximumRedemptions, Long maximumBudgetCentavos) {
            return (maximumRedemptions != null
                            && reservedRedemptions + redeemedRedemptions >= maximumRedemptions)
                    || (maximumBudgetCentavos != null
                            && reservedDiscountCentavos + redeemedDiscountCentavos >= maximumBudgetCentavos);
        }
    }

    /**
     * Holds the capacity this order's promotions need for the next {@link #HOLD}. It must run inside the checkout
     * transaction: the order, its applications and these holds can only exist together.
     *
     * @throws ApiProblemException {@code 409} when a limited campaign has no capacity left for this order; the
     *         whole checkout is then rolled back and no payment is started
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reserve(TenantId tenant, UUID orderId, List<ReservedPromotion> promotions, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(promotions, "promotions");
        Objects.requireNonNull(now, "now");
        List<ReservedPromotion> ordered = promotions.stream()
                .sorted(Comparator.comparing(ReservedPromotion::promotionId))
                .toList();
        for (ReservedPromotion promotion : ordered) {
            createCounters(tenant, promotion.promotionId(), now);
            Capacity capacity = lockCapacity(tenant, promotion.promotionId(), promotion.revisionNumber());
            if (capacity.limited() && !capacity.admits(1, promotion.discountCentavos())) {
                LOG.info("Checkout refused: a merchant promotion has reached its limit revision={}",
                        promotion.revisionNumber());
                throw exhausted();
            }
            insertReservation(tenant, orderId, promotion, capacity.limited(), now);
            if (capacity.limited()) {
                moveCapacity(tenant, promotion.promotionId(), 1, promotion.discountCentavos(), 0, 0, 0, 0, now);
            }
        }
    }

    /**
     * Turns this order's holds into redemptions. It must run inside the transaction that releases the order, so a
     * paid order and its redemption can never disagree; a repeat of the same provider event finds the holds already
     * redeemed and changes nothing.
     *
     * @return how many holds this call redeemed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int redeem(TenantId tenant, UUID orderId, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(now, "now");
        int redeemed = 0;
        for (Held held : heldBy(tenant, orderId)) {
            if (held.state() == State.REDEEMED) {
                continue;
            }
            if (held.state() == State.RELEASED && held.releaseReason() == ReleaseReason.SUPERSEDED) {
                // The statutory benefit was selected instead, so this campaign's discount was never granted:
                // counting it would overstate the campaign's redemptions, budget and analytics.
                LOG.debug("A superseded promotion hold was not redeemed");
                continue;
            }
            lockCounters(tenant, held.promotionId());
            if (!settle(tenant, held, State.REDEEMED, null, now)) {
                continue;
            }
            boolean heldCapacity = held.state() == State.RESERVED && held.holdsCapacity();
            moveCapacity(tenant, held.promotionId(), heldCapacity ? -held.redemptions() : 0,
                    heldCapacity ? -held.discountCentavos() : 0, held.redemptions(), held.discountCentavos(),
                    0, 0, now);
            if (held.state() == State.RELEASED) {
                LOG.warn("A released promotion hold was redeemed because the order was paid after all");
            }
            redeemed++;
        }
        return redeemed;
    }

    /**
     * Gives this order's live holds back to their campaigns. A redemption is never released: the order was paid.
     *
     * @return how many holds this call released
     */
    @Transactional
    public int release(TenantId tenant, UUID orderId, ReleaseReason reason, Instant now) {
        return releaseApplications(tenant, orderId, null, reason, now);
    }

    /**
     * Gives back the capacity of the named applications only, leaving every other hold of the order alone. This is
     * what a statutory selection does to a merchant campaign it superseded: the discount was never granted, so the
     * campaign must not be counted, charged against its budget or reported.
     *
     * @param applicationIds the applications to release, or null for every hold of the order
     * @return how many holds this call released
     */
    @Transactional
    public int releaseApplications(TenantId tenant, UUID orderId, Collection<UUID> applicationIds,
            ReleaseReason reason, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(now, "now");
        Set<UUID> named = applicationIds == null ? null : Set.copyOf(applicationIds);
        int released = 0;
        for (Held held : heldBy(tenant, orderId)) {
            if (held.state() != State.RESERVED || (named != null && !named.contains(held.applicationId()))) {
                continue;
            }
            lockCounters(tenant, held.promotionId());
            if (!settle(tenant, held, State.RELEASED, reason, now)) {
                continue;
            }
            if (held.holdsCapacity()) {
                moveCapacity(tenant, held.promotionId(), -held.redemptions(), -held.discountCentavos(),
                        0, 0, 0, 0, now);
            }
            released++;
        }
        if (released > 0) {
            LOG.info("Promotion capacity released holds={} reason={}", released, reason);
        }
        return released;
    }

    /**
     * Annuls this order's redemptions because the order was refunded in full. Every {@code REDEEMED} hold becomes
     * {@code REVERSED} with reason {@code REFUNDED}, which takes it out of {@code redeemed_*} and into
     * {@code reversed_*} in the same breath: the capacity rule stays {@code reserved + redeemed < maximum}, so the
     * campaign admits exactly one more order per reversal and {@code reversed_*} is a reporting counter and
     * nothing more.
     *
     * <p>It must run inside the transaction that wrote the refund: the counter-reconciliation trigger proves all
     * six counters against the rows at that transaction's commit, so a reversal that could start its own
     * transaction would make the refund and the reversal separable. The row's {@code settled_at} is deliberately
     * left at the redemption time, so a reversal cannot move a sale into a different date window and rewrite a
     * closed campaign report.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reverse(TenantId tenant, UUID orderId, Instant now) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(now, "now");
        int reversed = 0;
        for (Held held : heldBy(tenant, orderId)) {
            if (held.state() != State.REDEEMED) {
                continue;
            }
            lockCounters(tenant, held.promotionId());
            if (!reverseRedemption(tenant, held, now)) {
                continue;
            }
            moveCapacity(tenant, held.promotionId(), 0, 0, -held.redemptions(), -held.discountCentavos(),
                    held.redemptions(), held.discountCentavos(), now);
            reversed++;
        }
        if (reversed > 0) {
            LOG.info("Promotion capacity reversed redemptions={}", reversed);
        }
    }

    /**
     * Claims the orders whose holds have lapsed, so the expiry pass can ask the payment side about each of them
     * without holding a database transaction open. A lease keeps another instance, and the next pass, off the same
     * order until it is given up. Nothing is released here: a lapsed hold is only a candidate.
     */
    @Transactional
    public List<DueOrder> leaseDue(Instant now, int batchSize, Duration lease) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(lease, "lease");
        if (batchSize < 1) {
            throw new IllegalArgumentException("The expiry batch size must be positive");
        }
        List<DueOrder> leased = jdbc.sql("""
                update promotion_reservations
                   set lease_expires_at = :leaseUntil, updated_at = :now
                 where (restaurant_id, id) in (
                       select restaurant_id, id
                         from promotion_reservations
                        where state = 'RESERVED' and holds_capacity and expires_at <= :now
                          and (lease_expires_at is null or lease_expires_at <= :now)
                        order by expires_at
                        limit :batch
                        for update skip locked)
                returning restaurant_id, order_id
                """)
                .param("leaseUntil", databaseTime(now.plus(lease)))
                .param("now", databaseTime(now))
                .param("batch", batchSize)
                .query((row, number) -> new DueOrder(new TenantId(row.getObject("restaurant_id", UUID.class)),
                        row.getObject("order_id", UUID.class)))
                .list();
        Set<DueOrder> distinct = new LinkedHashSet<>(leased);
        return List.copyOf(distinct);
    }

    /** What one campaign has used so far, or zeros when no order has received it yet. */
    @Transactional(readOnly = true)
    public PromotionUsage usage(TenantId tenant, UUID promotionId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(promotionId, "promotionId");
        return jdbc.sql("""
                select reserved_redemptions, reserved_discount_centavos,
                       redeemed_redemptions, redeemed_discount_centavos
                  from promotion_usage_counters
                 where restaurant_id = :tenant and promotion_id = :promotionId
                """)
                .param("tenant", tenant.value())
                .param("promotionId", promotionId)
                .query((row, number) -> new PromotionUsage(row.getLong("reserved_redemptions"),
                        row.getLong("reserved_discount_centavos"), row.getLong("redeemed_redemptions"),
                        row.getLong("redeemed_discount_centavos")))
                .optional()
                .orElseGet(PromotionUsage::none);
    }

    private void createCounters(TenantId tenant, UUID promotionId, Instant now) {
        jdbc.sql("""
                insert into promotion_usage_counters (restaurant_id, promotion_id, updated_at)
                values (:tenant, :promotionId, :now)
                on conflict (restaurant_id, promotion_id) do nothing
                """)
                .param("tenant", tenant.value())
                .param("promotionId", promotionId)
                .param("now", databaseTime(now))
                .update();
    }

    /** Locks the campaign's counter row for the rest of the transaction and reads it with the revision's limits. */
    private Capacity lockCapacity(TenantId tenant, UUID promotionId, int revisionNumber) {
        Used used = lockCounters(tenant, promotionId);
        return jdbc.sql("""
                select maximum_redemptions, maximum_budget_centavos
                  from promotion_revisions
                 where restaurant_id = :tenant and promotion_id = :promotionId
                   and revision_number = :revision
                """)
                .param("tenant", tenant.value())
                .param("promotionId", promotionId)
                .param("revision", revisionNumber)
                .query((row, number) -> new Capacity(used, nullableLong(row, "maximum_redemptions"),
                        nullableLong(row, "maximum_budget_centavos")))
                .optional()
                .orElseThrow(() -> new IllegalStateException("The promotion revision of an order is missing"));
    }

    private Used lockCounters(TenantId tenant, UUID promotionId) {
        return jdbc.sql("""
                select reserved_redemptions, reserved_discount_centavos,
                       redeemed_redemptions, redeemed_discount_centavos
                  from promotion_usage_counters
                 where restaurant_id = :tenant and promotion_id = :promotionId
                 for update
                """)
                .param("tenant", tenant.value())
                .param("promotionId", promotionId)
                .query((row, number) -> new Used(row.getLong("reserved_redemptions"),
                        row.getLong("reserved_discount_centavos"), row.getLong("redeemed_redemptions"),
                        row.getLong("redeemed_discount_centavos")))
                .optional()
                .orElseThrow(() -> new IllegalStateException("The usage counters of a promotion are missing"));
    }

    private void insertReservation(TenantId tenant, UUID orderId, ReservedPromotion promotion,
            boolean holdsCapacity, Instant now) {
        jdbc.sql("""
                insert into promotion_reservations
                  (id, restaurant_id, promotion_id, revision_number, order_id, application_id, state,
                   holds_capacity, redemptions, discount_centavos, reserved_at, expires_at, created_at, updated_at)
                values
                  (:id, :tenant, :promotionId, :revision, :orderId, :applicationId, 'RESERVED',
                   :holdsCapacity, 1, :discount, :now, :expiresAt, :now, :now)
                """)
                .param("id", UUID.randomUUID())
                .param("tenant", tenant.value())
                .param("promotionId", promotion.promotionId())
                .param("revision", promotion.revisionNumber())
                .param("orderId", orderId)
                .param("applicationId", promotion.applicationId())
                .param("holdsCapacity", holdsCapacity)
                .param("discount", promotion.discountCentavos())
                .param("now", databaseTime(now))
                .param("expiresAt", databaseTime(now.plus(HOLD)))
                .update();
    }

    /** @return false when another transaction settled this hold first; it is then left exactly as it is */
    private boolean settle(TenantId tenant, Held held, State target, ReleaseReason reason, Instant now) {
        return jdbc.sql("""
                update promotion_reservations
                   set state = :target, settled_at = :now, lease_expires_at = null,
                       release_reason = :reason, updated_at = :now
                 where restaurant_id = :tenant and id = :id and state = :expected
                """)
                .param("target", target.name())
                .param("now", databaseTime(now))
                .param("reason", reason == null ? null : reason.name())
                .param("tenant", tenant.value())
                .param("id", held.id())
                .param("expected", held.state().name())
                .update() == 1;
    }

    /**
     * Moves this order's redemption to {@code REVERSED} without touching {@code settled_at}, which the shared
     * {@code settle(...)} rewrites.
     *
     * @return false when another transaction reversed this redemption first; it is then left exactly as it is
     */
    private boolean reverseRedemption(TenantId tenant, Held held, Instant now) {
        return jdbc.sql("""
                update promotion_reservations
                   set state = 'REVERSED', release_reason = :reason, updated_at = :now
                 where restaurant_id = :tenant and id = :id and state = 'REDEEMED'
                """)
                .param("reason", ReleaseReason.REFUNDED.name())
                .param("now", databaseTime(now))
                .param("tenant", tenant.value())
                .param("id", held.id())
                .update() == 1;
    }

    private void moveCapacity(TenantId tenant, UUID promotionId, long reservedRedemptions,
            long reservedDiscountCentavos, long redeemedRedemptions, long redeemedDiscountCentavos,
            long reversedRedemptions, long reversedDiscountCentavos, Instant now) {
        jdbc.sql("""
                update promotion_usage_counters
                   set reserved_redemptions = reserved_redemptions + :reservedCount,
                       reserved_discount_centavos = reserved_discount_centavos + :reservedDiscount,
                       redeemed_redemptions = redeemed_redemptions + :redeemedCount,
                       redeemed_discount_centavos = redeemed_discount_centavos + :redeemedDiscount,
                       reversed_redemptions = reversed_redemptions + :reversedCount,
                       reversed_discount_centavos = reversed_discount_centavos + :reversedDiscount,
                       updated_at = :now
                 where restaurant_id = :tenant and promotion_id = :promotionId
                """)
                .param("reservedCount", reservedRedemptions)
                .param("reservedDiscount", reservedDiscountCentavos)
                .param("redeemedCount", redeemedRedemptions)
                .param("redeemedDiscount", redeemedDiscountCentavos)
                .param("reversedCount", reversedRedemptions)
                .param("reversedDiscount", reversedDiscountCentavos)
                .param("now", databaseTime(now))
                .param("tenant", tenant.value())
                .param("promotionId", promotionId)
                .update();
    }

    /** The holds of one order, in promotion-id order so every caller locks its campaigns in the same order. */
    private List<Held> heldBy(TenantId tenant, UUID orderId) {
        return jdbc.sql("""
                select id, promotion_id, application_id, state, holds_capacity, redemptions,
                       discount_centavos, release_reason
                  from promotion_reservations
                 where restaurant_id = :tenant and order_id = :orderId
                 order by promotion_id
                """)
                .param("tenant", tenant.value())
                .param("orderId", orderId)
                .query((row, number) -> new Held(row.getObject("id", UUID.class),
                        row.getObject("promotion_id", UUID.class),
                        row.getObject("application_id", UUID.class), State.valueOf(row.getString("state")),
                        row.getBoolean("holds_capacity"), row.getLong("redemptions"),
                        row.getLong("discount_centavos"), nullableReason(row)))
                .list();
    }

    private static ApiProblemException exhausted() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "A deal on this order has just run out. Review your order and try again.");
    }

    private static OffsetDateTime databaseTime(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Long nullableLong(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    private static ReleaseReason nullableReason(ResultSet row) throws SQLException {
        String reason = row.getString("release_reason");
        return reason == null ? null : ReleaseReason.valueOf(reason);
    }

    private enum State {
        RESERVED,
        REDEEMED,
        RELEASED,
        REVERSED
    }

    private record Held(UUID id, UUID promotionId, UUID applicationId, State state, boolean holdsCapacity,
            long redemptions, long discountCentavos, ReleaseReason releaseReason) {
    }

    private record Used(long reservedRedemptions, long reservedDiscountCentavos, long redeemedRedemptions,
            long redeemedDiscountCentavos) {
    }


    /** What one campaign has left: its locked counters beside the limits of the revision being applied. */
    private record Capacity(Used used, Long maximumRedemptions, Long maximumBudgetCentavos) {

        boolean limited() {
            return maximumRedemptions != null || maximumBudgetCentavos != null;
        }

        boolean admits(long redemptions, long discountCentavos) {
            long count = used.reservedRedemptions() + used.redeemedRedemptions() + redemptions;
            long cost = used.reservedDiscountCentavos() + used.redeemedDiscountCentavos() + discountCentavos;
            return (maximumRedemptions == null || count <= maximumRedemptions)
                    && (maximumBudgetCentavos == null || cost <= maximumBudgetCentavos);
        }
    }

}
