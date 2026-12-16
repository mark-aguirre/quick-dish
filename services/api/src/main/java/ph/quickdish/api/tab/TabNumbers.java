package ph.quickdish.api.tab;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Hands out readable tab numbers, counted per restaurant per calendar day in {@code Asia/Manila} and displayed as
 * "Tab 7". One upsert both creates the day's counter and increments it, and it holds the counter row until the
 * opening transaction ends: concurrent openings of one restaurant are therefore numbered one at a time and never
 * share a number, and an opening that rolls back gives its number back.
 *
 * <p>It is a counter of its own rather than the order sequence. Sharing that one would make a tab consume an order
 * number, so the restaurant's printed tickets would skip and "Order 7" and "Tab 7" could not both exist on one
 * evening.
 */
@Component
class TabNumbers {

    /** The restaurant's business day, the same one order numbers and receipts are counted in. */
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Manila");

    private final JdbcClient jdbc;

    TabNumbers(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The next number of the restaurant for that day. Must run inside the transaction that opens the tab. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int next(TenantId tenant, LocalDate day) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(day, "day");
        Long sequence = jdbc.sql("""
                insert into restaurant_daily_tab_counters (restaurant_id, business_date, last_number)
                values (:restaurantId, :day, 1)
                on conflict (restaurant_id, business_date)
                do update set last_number = restaurant_daily_tab_counters.last_number + 1
                returning last_number
                """)
                .param("restaurantId", tenant.value())
                .param("day", day)
                .query(Long.class)
                .single();
        return Math.toIntExact(sequence);
    }

    /**
     * The reference one share's payment carries, such as {@code 7-S2}. It is derived from the tab number so it
     * stays readable on a bank statement and unique per restaurant per day, and the settlement compares it with
     * what the provider reported before anything is marked paid.
     */
    static String paymentReference(int tabNumber, int shareIndex) {
        return tabNumber + "-S" + (shareIndex + 1);
    }
}
