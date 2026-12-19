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
     * stays readable on a bank statement, and the settlement compares it with what the provider reported before
     * anything is marked paid: without a reference of its own, a misrouted provider event would have nothing to be
     * compared against.
     *
     * <p>A tab can be split more than once — a table that cancels its plan and asks for the bill again gets a
     * second one — and a cancelled plan's shares keep their rows and their references for ever. So from the second
     * plan on, the reference carries that plan's ordinal: {@code 7-S2} is the first plan's second share and
     * {@code 7-2S2} the second plan's. The common case therefore reads exactly as it did, and no two shares of one
     * restaurant can collide on the unique key.
     *
     * @param planOrdinal this plan's place on the tab, counted from one
     */
    static String paymentReference(int tabNumber, int planOrdinal, int shareIndex) {
        String plan = planOrdinal <= 1 ? "" : String.valueOf(planOrdinal);
        return tabNumber + "-" + plan + "S" + (shareIndex + 1);
    }

    /** How a tab is named in a trail a person reads, which is the number the diners and the console see. */
    static String label(int tabNumber) {
        return "Tab " + tabNumber;
    }
}
