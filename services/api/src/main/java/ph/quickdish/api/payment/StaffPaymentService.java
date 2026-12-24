package ph.quickdish.api.payment;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.payment.StaffPaymentViews.PaymentPage;
import ph.quickdish.api.payment.StaffPaymentViews.PaymentSummary;
import ph.quickdish.api.payment.StaffPaymentViews.PaymentView;
import ph.quickdish.api.tenant.PaymentEnvironment;

/** Tenant-scoped, read-only payment monitoring for restaurant administrators. */
@Service
@PreAuthorize("hasAuthority('PERM_PAYMENT_READ')")
public class StaffPaymentService {

    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 100;

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Manila");
    private static final String CURRENCY = "PHP";
    private static final Pattern MASKED_REFERENCE = Pattern.compile(".*\\*{4}([a-z0-9]{4})$", Pattern.CASE_INSENSITIVE);
    /**
     * Every join is a left join. A share of a tab is paid by an ordinary {@code payments} row whose
     * {@code order_id} is null, so the inner join this used to make on {@code orders} hid every tab-share payment
     * from the Payments screen completely: a cashier could take PHP 420 for a share and find nothing on the
     * screen that records it. The tab is joined through the share, so a share's row can still name the table the
     * money was taken at.
     */
    private static final String FROM = """
              from payments p
              left join orders o on o.restaurant_id = p.restaurant_id and o.id = p.order_id
              left join tab_shares s on s.restaurant_id = p.restaurant_id and s.id = p.tab_share_id
              left join tabs t on t.restaurant_id = s.restaurant_id and t.id = s.tab_id
              left join staff_users u on u.restaurant_id = p.restaurant_id and u.id = p.collected_by
            """;
    private static final String BASE_FILTERS = """
             where p.restaurant_id = :restaurantId
               and (cast(:from as timestamptz) is null or p.created_at >= cast(:from as timestamptz))
               and (cast(:until as timestamptz) is null or p.created_at < cast(:until as timestamptz))
               and (cast(:search as varchar) is null
                    or lower(coalesce(o.order_number, s.payment_reference, '')) like
                       cast(:searchPattern as varchar) escape '!'
                    or lower(coalesce(o.table_label, t.table_label, '')) like
                       cast(:searchPattern as varchar) escape '!'
                    or lower(coalesce(o.chair_label, s.chair_label, s.label, '')) like
                       cast(:searchPattern as varchar) escape '!'
                    or lower(p.provider) like cast(:searchPattern as varchar) escape '!'
                    or lower(coalesce(p.payment_method, '')) like cast(:searchPattern as varchar) escape '!'
                    or lower(coalesce(p.provider_session_id, '')) like cast(:searchPattern as varchar) escape '!'
                    or lower(coalesce(p.provider_payment_id, '')) like cast(:searchPattern as varchar) escape '!'
                    or (cast(:referenceSuffix as varchar) is not null and
                        (right(lower(coalesce(p.provider_session_id, '')), 4) = cast(:referenceSuffix as varchar)
                         or right(lower(coalesce(p.provider_payment_id, '')), 4) = cast(:referenceSuffix as varchar))))
            """;
    private static final String LIST_FILTERS = """
               and (cast(:status as varchar) is null or p.status = cast(:status as varchar))
               and (cast(:groupName as varchar) is null
                    or (cast(:groupName as varchar) = 'SUCCESSFUL' and p.status = 'PAID')
                    or (cast(:groupName as varchar) = 'PENDING' and p.status in ('CREATING', 'PENDING'))
                    or (cast(:groupName as varchar) = 'FAILED' and p.status in ('FAILED', 'EXPIRED')))
            """;
    private static final String COLUMNS = """
            select p.id, p.order_id, o.order_number,
                   coalesce(o.table_label, t.table_label) as table_label,
                   coalesce(o.chair_label, s.chair_label, s.label) as chair_label,
                   coalesce(o.restaurant_name, t.restaurant_name) as restaurant_name,
                   p.provider, p.environment,
                   p.status, p.amount_centavos, p.currency, p.payment_method, p.provider_session_id,
                   p.provider_payment_id, p.paid_at, p.reconciliation_code, p.last_failure_code,
                   p.created_at, p.updated_at, p.refunded_centavos, p.refund_pending_centavos,
                   p.tendered_centavos, p.change_centavos, p.collected_by, u.display_name as collected_by_name,
                   (select count(*) from order_refunds r
                     where r.restaurant_id = p.restaurant_id and r.payment_id = p.id) as refund_count
            """;
    private static final String SUMMARY = """
            select count(*) as total_count,
                   count(*) filter (where p.status = 'PAID') as successful_count,
                   coalesce(sum(p.amount_centavos) filter (where p.status = 'PAID'), 0) as collected_centavos,
                   count(*) filter (where p.status in ('CREATING', 'PENDING')) as pending_count,
                   coalesce(sum(p.amount_centavos) filter (where p.status in ('CREATING', 'PENDING')), 0)
                       as pending_centavos,
                   count(*) filter (where p.status in ('FAILED', 'EXPIRED')) as failed_count,
                   coalesce(sum(p.refunded_centavos), 0) as refunded_centavos
            """;

    private final JdbcClient jdbc;

    StaffPaymentService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public PaymentPage list(PaymentStatus status, PaymentStatusGroup group, LocalDate from, LocalDate to, String query,
            int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST,
                    "page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "from must not be after to.");
        }
        TenantId tenant = TenantContext.requireTenantId();
        String statusName = status == null ? null : status.name();
        String groupName = group == null ? null : group.name();
        String search = normalize(query);
        String searchPattern = search == null ? null : like(search);
        String referenceSuffix = referenceSuffix(search);
        OffsetDateTime start = from == null ? null : from.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        OffsetDateTime until = to == null ? null : to.plusDays(1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();

        PaymentSummary summary = jdbc.sql(SUMMARY + FROM + BASE_FILTERS)
                .param("restaurantId", tenant.value()).param("from", start).param("until", until)
                .param("search", search).param("searchPattern", searchPattern).param("referenceSuffix", referenceSuffix)
                .query((rs, row) -> {
                    long collected = rs.getLong("collected_centavos");
                    long refunded = rs.getLong("refunded_centavos");
                    return new PaymentSummary(rs.getLong("total_count"), rs.getLong("successful_count"), collected,
                            rs.getLong("pending_count"), rs.getLong("pending_centavos"),
                            rs.getLong("failed_count"), refunded, collected - refunded);
                })
                .single();

        long total = jdbc.sql("select count(*)" + FROM + BASE_FILTERS + LIST_FILTERS)
                .param("restaurantId", tenant.value()).param("from", start).param("until", until)
                .param("search", search).param("searchPattern", searchPattern).param("referenceSuffix", referenceSuffix)
                .param("status", statusName).param("groupName", groupName)
                .query(Long.class).single();

        List<PaymentView> rows = jdbc.sql(COLUMNS + FROM + BASE_FILTERS + LIST_FILTERS
                        + " order by p.created_at desc, p.id desc limit :limit offset :offset")
                .param("restaurantId", tenant.value()).param("from", start).param("until", until)
                .param("search", search).param("searchPattern", searchPattern).param("referenceSuffix", referenceSuffix)
                .param("status", statusName).param("groupName", groupName)
                .param("limit", size).param("offset", (long) page * size)
                .query((rs, row) -> {
                    long amount = rs.getLong("amount_centavos");
                    long refunded = rs.getLong("refunded_centavos");
                    long refundPending = rs.getLong("refund_pending_centavos");
                    return new PaymentView(rs.getObject("id", UUID.class),
                            rs.getObject("order_id", UUID.class), rs.getString("order_number"),
                            rs.getString("table_label"), rs.getString("chair_label"),
                            rs.getString("restaurant_name"), rs.getString("provider"),
                            PaymentEnvironment.valueOf(rs.getString("environment")),
                            PaymentStatus.valueOf(rs.getString("status")), amount, CURRENCY,
                            rs.getString("payment_method"), ProviderIds.mask(rs.getString("provider_session_id")),
                            ProviderIds.mask(rs.getString("provider_payment_id")), instant(rs, "paid_at"),
                            rs.getString("reconciliation_code"), rs.getString("last_failure_code"),
                            instant(rs, "created_at"), instant(rs, "updated_at"),
                            RefundState.of(amount, refunded, refundPending), refunded, refundPending,
                            amount - refunded - refundPending, rs.getLong("refund_count"),
                            rs.getObject("tendered_centavos", Long.class),
                            rs.getObject("change_centavos", Long.class),
                            collector(rs));
                })
                .list();
        return new PaymentPage(rows, page, size, total, (int) ((total + size - 1) / size), summary);
    }

    private static String normalize(String query) {
        if (query == null || query.isBlank()) return null;
        return query.trim().toLowerCase(Locale.ROOT);
    }

    private static String like(String query) {
        return "%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static String referenceSuffix(String query) {
        if (query == null) return null;
        Matcher matcher = MASKED_REFERENCE.matcher(query);
        return matcher.matches() ? matcher.group(1).toLowerCase(Locale.ROOT) : null;
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /** Who took the cash, or null for a payment that reached a provider and nobody's hands. */
    private static StaffPaymentViews.CashCollector collector(java.sql.ResultSet rs) throws java.sql.SQLException {
        UUID id = rs.getObject("collected_by", UUID.class);
        return id == null ? null : new StaffPaymentViews.CashCollector(id, rs.getString("collected_by_name"));
    }
}
