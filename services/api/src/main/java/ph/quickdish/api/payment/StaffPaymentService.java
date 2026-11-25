package ph.quickdish.api.payment;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.payment.StaffPaymentViews.PaymentPage;
import ph.quickdish.api.payment.StaffPaymentViews.PaymentView;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Staff reads of the restaurant's payments for {@code ADMIN} staff. The restaurant is the one bound in
 * {@link TenantContext} (from the verified access token) and is a predicate of every query. Lists are paged with a
 * bounded page size, filtered only by the allowlisted {@code status} and created-date range, and sorted newest first
 * with the id as tie-breaker. The result carries masked provider identifiers and nothing from a webhook inbox row or
 * credential. The SQL text is fixed: filter values reach the database only as bound parameters.
 */
@Service
@PreAuthorize("hasRole('ADMIN')")
public class StaffPaymentService {

    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 100;

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Manila");
    private static final String CURRENCY = "PHP";
    private static final String COLUMNS = """
            select p.id, p.order_id, p.provider, p.environment, p.status, p.amount_centavos, p.currency,
                   p.provider_session_id, p.provider_payment_id, p.paid_at, p.reconciliation_code,
                   p.last_failure_code, p.created_at, p.updated_at
              from payments p
            """;
    private static final String FILTERS = """
             where p.restaurant_id = :restaurantId
               and (cast(:status as varchar) is null or p.status = cast(:status as varchar))
               and (cast(:from as timestamptz) is null or p.created_at >= cast(:from as timestamptz))
               and (cast(:until as timestamptz) is null or p.created_at < cast(:until as timestamptz))
            """;

    private final JdbcClient jdbc;

    StaffPaymentService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param status only payments in this status, or null for every status
     * @param from only payments created on or after this restaurant-local (Asia/Manila) date, or null
     * @param to only payments created on or before this date, or null
     * @param page zero-based page number
     * @param size rows per page, 1 to {@link #MAX_PAGE_SIZE}
     */
    @Transactional(readOnly = true)
    public PaymentPage list(PaymentStatus status, LocalDate from, LocalDate to, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST,
                    "page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "from must not be after to.");
        }
        TenantId tenant = TenantContext.requireTenantId();
        String statusName = status == null ? null : status.name();
        OffsetDateTime start = from == null ? null : from.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        OffsetDateTime until = to == null ? null : to.plusDays(1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        long total = jdbc.sql("select count(*) from payments p" + FILTERS)
                .param("restaurantId", tenant.value()).param("status", statusName)
                .param("from", start).param("until", until)
                .query(Long.class).single();
        List<PaymentView> rows = jdbc.sql(COLUMNS + FILTERS
                        + " order by p.created_at desc, p.id desc limit :limit offset :offset")
                .param("restaurantId", tenant.value()).param("status", statusName)
                .param("from", start).param("until", until)
                .param("limit", size).param("offset", (long) page * size)
                .query((rs, n) -> new PaymentView(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                        rs.getString("provider"), PaymentEnvironment.valueOf(rs.getString("environment")),
                        PaymentStatus.valueOf(rs.getString("status")), rs.getLong("amount_centavos"), CURRENCY,
                        ProviderIds.mask(rs.getString("provider_session_id")),
                        ProviderIds.mask(rs.getString("provider_payment_id")), instant(rs, "paid_at"),
                        rs.getString("reconciliation_code"), rs.getString("last_failure_code"),
                        instant(rs, "created_at"), instant(rs, "updated_at")))
                .list();
        return new PaymentPage(rows, page, size, total, (int) ((total + size - 1) / size));
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
