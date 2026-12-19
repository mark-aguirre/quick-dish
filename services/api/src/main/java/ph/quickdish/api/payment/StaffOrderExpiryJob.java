package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.promotion.PromotionReservationService;

/**
 * Closes a staff-entered order nobody paid for.
 *
 * <p>A cashier mis-keys an order in a rush and walks away from it. Today only the promotion-hold pass closes an
 * abandoned checkout, so an order that took no promotion holds nothing back — but it does hold <em>stock</em>, and
 * a counter order left open would quietly sell out a tracked product. This pass finds those orders and closes them
 * through the shipped {@link PaymentExpiryService#expireUnpaidCheckout}, which restores the stock, releases any
 * hold and writes {@code PAYMENT_FAILED}, exactly as an abandoned diner checkout is closed.
 *
 * <p>The window is {@link PromotionReservationService#HOLD}, so a counter order loses its stock reservation at the
 * same moment a diner order loses its promotion capacity rather than at some other time nobody chose.
 *
 * <p>Each pass is bounded and safe to repeat: an order that is no longer awaiting payment is left exactly as it is.
 * A cashier who notices in time cancels the order themselves, which is the shipped unpaid cancel.
 */
@Component
class StaffOrderExpiryJob {

    /** How long a counter order may wait for its money before it is closed. */
    static final Duration WINDOW = PromotionReservationService.HOLD;

    private static final Logger LOG = LoggerFactory.getLogger(StaffOrderExpiryJob.class);
    private static final int BATCH_SIZE = 50;

    private final JdbcClient jdbc;
    private final PaymentExpiryService expiry;
    private final Clock clock;

    StaffOrderExpiryJob(JdbcClient jdbc, PaymentExpiryService expiry, Clock clock) {
        this.jdbc = jdbc;
        this.expiry = expiry;
        this.clock = clock;
    }

    /** The timer. Never throws, so the timer keeps running and the next pass retries. */
    @Scheduled(fixedDelayString = "${quickdish.payment.staff-order-expiry.interval:PT5M}",
            initialDelayString = "${quickdish.payment.staff-order-expiry.initial-delay:PT2M}")
    void run() {
        try {
            close(clock.instant());
        } catch (RuntimeException e) {
            LOG.warn("The staff order expiry pass failed errorType={}", e.getClass().getSimpleName());
        }
    }

    /**
     * One bounded pass as of {@code now}.
     *
     * @return how many orders this pass closed
     */
    int close(Instant now) {
        List<Abandoned> orders = due(now);
        int closed = 0;
        for (Abandoned order : orders) {
            // Outside any transaction of ours: the expiry service opens its own around the provider call, and a
            // staff-entered order has no session to close, so the provider is never reached for one.
            if (expiry.expireUnpaidCheckout(order.tenant(), order.orderId())
                    == PaymentExpiryService.Outcome.CLOSED) {
                closed++;
            }
        }
        if (closed > 0) {
            LOG.info("Unpaid counter orders closed count={}", closed);
        }
        return closed;
    }

    /**
     * Staff-entered orders still waiting for money past the window. It reads across restaurants because it serves
     * all of them, and every row it then writes is addressed by its own restaurant id and id.
     */
    private List<Abandoned> due(Instant now) {
        return jdbc.sql("""
                select restaurant_id, id
                  from orders
                 where channel <> 'DINE_IN_QR' and status = 'AWAITING_PAYMENT' and created_at < :cutoff
                 order by created_at
                 limit :batch
                """)
                .param("cutoff", OffsetDateTime.ofInstant(now.minus(WINDOW), ZoneOffset.UTC))
                .param("batch", BATCH_SIZE)
                .query((rs, row) -> new Abandoned(new TenantId(rs.getObject("restaurant_id", UUID.class)),
                        rs.getObject("id", UUID.class)))
                .list();
    }

    private record Abandoned(TenantId tenant, UUID orderId) {
    }
}
