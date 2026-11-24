package ph.quickdish.api.ordering;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Hands out readable order numbers: {@code YYYYMMDD-NNNN}, counted per restaurant per calendar day in
 * {@code Asia/Manila}. One upsert both creates the day's counter and increments it, and it holds the counter row
 * until the checkout transaction ends. Concurrent checkouts of one restaurant are therefore numbered one at a time
 * and never share a number, and a checkout that rolls back gives its number back. Different restaurants never touch
 * each other's counter.
 */
@Component
class OrderNumbers {

    /** The restaurant's business day. */
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Manila");

    private final JdbcClient jdbc;

    OrderNumbers(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The next number of the restaurant for that day. Must run inside the transaction that stores the order. */
    @Transactional(propagation = Propagation.MANDATORY)
    public String next(TenantId tenant, LocalDate day) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(day, "day");
        long sequence = jdbc.sql("insert into restaurant_daily_order_counters (restaurant_id, order_date, last_number) "
                        + "values (:restaurantId, :day, 1) "
                        + "on conflict (restaurant_id, order_date) "
                        + "do update set last_number = restaurant_daily_order_counters.last_number + 1 "
                        + "returning last_number")
                .param("restaurantId", tenant.value())
                .param("day", day)
                .query(Long.class)
                .single();
        return format(day, sequence);
    }

    /** {@code YYYYMMDD-NNNN}; the sequence keeps at least four digits and grows past 9999 rather than failing. */
    static String format(LocalDate day, long sequence) {
        return day.format(DateTimeFormatter.BASIC_ISO_DATE) + "-%04d".formatted(sequence);
    }
}
