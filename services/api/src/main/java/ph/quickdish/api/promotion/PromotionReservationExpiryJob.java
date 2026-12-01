package ph.quickdish.api.promotion;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ph.quickdish.api.payment.PaymentExpiryService;
import ph.quickdish.api.promotion.PromotionReservationService.DueOrder;
import ph.quickdish.api.promotion.PromotionReservationService.ReleaseReason;

/**
 * Gives a limited campaign back the capacity of a checkout nobody paid for, and only then.
 *
 * <p>A hold lasts {@link PromotionReservationService#HOLD}. When it lapses the order is not abandoned by
 * assumption: the pass leases the lapsed holds, then asks the payment side to close that order's unpaid checkout at
 * the provider, with no database transaction open for the network call. Only a confirmed close releases the
 * capacity. A payment that was already made, a provider that still reports the session as payable, and a provider
 * that would not answer all leave the capacity exactly where it is, so a customer who is paying right now can never
 * lose the deal they were shown, and a paid webhook racing this pass redeems the hold instead.
 *
 * <p>Each pass is bounded, safe to run on several instances at once (the lease is taken with {@code FOR UPDATE SKIP
 * LOCKED}), and safe to repeat: an order whose checkout is already closed is closed again with nothing left to
 * change, and its holds are released then. Nothing here ever throws into the timer.
 */
@Component
class PromotionReservationExpiryJob {

    private static final Logger LOG = LoggerFactory.getLogger(PromotionReservationExpiryJob.class);
    /** How many lapsed holds one pass takes on; each one costs at most one provider call. */
    private static final int BATCH_SIZE = 50;
    /** How long a leased order is left alone, which is also how long an ambiguous answer is waited out. */
    private static final Duration LEASE = Duration.ofMinutes(5);

    /**
     * What one pass did, counted in orders.
     *
     * @param examined orders whose holds had lapsed and were leased
     * @param released orders whose checkout was confirmed closed, so their capacity went back
     * @param kept orders still holding their capacity, because nothing confirmed they will not be paid
     */
    record Summary(int examined, int released, int kept) {
    }

    private final PromotionReservationService reservations;
    private final PaymentExpiryService payments;
    private final Clock clock;

    PromotionReservationExpiryJob(PromotionReservationService reservations, PaymentExpiryService payments,
            Clock clock) {
        this.reservations = reservations;
        this.payments = payments;
        this.clock = clock;
    }

    /** The timer. Never throws, so the timer keeps running. */
    @Scheduled(fixedDelayString = "${quickdish.promotion.reservation.sweep-interval:PT1M}",
            initialDelayString = "${quickdish.promotion.reservation.initial-delay:PT1M}")
    void run() {
        try {
            sweep(clock.instant());
        } catch (RuntimeException e) {
            LOG.error("Promotion reservation expiry failed errorType={}", e.getClass().getSimpleName());
        }
    }

    /** One bounded pass as of {@code now}. */
    Summary sweep(Instant now) {
        List<DueOrder> due = reservations.leaseDue(now, BATCH_SIZE, LEASE);
        int released = 0;
        int kept = 0;
        for (DueOrder order : due) {
            PaymentExpiryService.Outcome outcome = payments.expireUnpaidCheckout(order.tenant(), order.orderId());
            if (outcome == PaymentExpiryService.Outcome.CLOSED) {
                reservations.release(order.tenant(), order.orderId(), ReleaseReason.EXPIRED, clock.instant());
                released++;
            } else {
                kept++;
            }
        }
        if (!due.isEmpty()) {
            LOG.info("Promotion holds examined after expiry orders={} released={} kept={}", due.size(), released,
                    kept);
        }
        return new Summary(due.size(), released, kept);
    }
}
