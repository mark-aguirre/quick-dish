package ph.quickdish.api.audit;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditViews.AuditActorView;
import ph.quickdish.api.audit.AuditViews.AuditEventPageView;
import ph.quickdish.api.audit.AuditViews.AuditEventView;
import ph.quickdish.api.audit.AuditViews.AuditOverrideApprovalView;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads one restaurant's audit trail. The restaurant always comes from the access token; no parameter can select
 * another, and an id from another restaurant in a filter simply matches nothing, because a filter is not a lookup
 * and discloses nothing.
 *
 * <p>Hand-written SQL and no entity, for the reason {@code reports} has none: the screen joins the trail to the
 * staff directory for two display names, and an entity here would put a mapping of this table inside a feature
 * that only ever reads it. Paging is by offset, which is how every other staff list in this product pages, and the
 * order is {@code occurred_at desc, id desc} so a page stays stable while new rows arrive.
 */
@Service
@PreAuthorize("hasAuthority('PERM_AUDIT_READ')")
public class AuditQueryService {

    static final int DEFAULT_PAGE_SIZE = 50;
    static final int MAX_PAGE_SIZE = 100;

    private static final String FILTERS = """
            where e.restaurant_id = :restaurantId
              and e.occurred_at >= :start
              and e.occurred_at < :until
              and (cast(:category as text) is null or e.category = cast(:category as text))
              and (cast(:event as text) is null or e.event = cast(:event as text))
              and (cast(:actorId as uuid) is null or e.actor_user_id = cast(:actorId as uuid))
              and (cast(:subjectType as text) is null or e.subject_type = cast(:subjectType as text))
              and (cast(:subjectId as uuid) is null or e.subject_id = cast(:subjectId as uuid))
            """;

    private static final String PAGE = """
            select e.id, e.occurred_at, e.event, e.category, e.source, e.actor_user_id, e.actor_roles,
                   actor.display_name as actor_display_name, e.subject_type, e.subject_id, e.subject_label,
                   e.details, e.override_grant_id, grant_row.granted_by,
                   manager.display_name as manager_display_name, e.request_id
            from audit_events e
            left join staff_users actor
                   on actor.restaurant_id = e.restaurant_id and actor.id = e.actor_user_id
            left join staff_override_grants grant_row
                   on grant_row.restaurant_id = e.restaurant_id and grant_row.id = e.override_grant_id
            left join staff_users manager
                   on manager.restaurant_id = e.restaurant_id and manager.id = grant_row.granted_by
            """ + FILTERS + """
            order by e.occurred_at desc, e.id desc
            limit :limit offset :offset
            """;

    private static final String COUNT = "select count(*) from audit_events e\n" + FILTERS;

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> DETAILS = new TypeReference<>() {
    };

    private final JdbcClient jdbc;

    AuditQueryService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One page of the restaurant's trail, newest first.
     *
     * @param category one {@link AuditCategory} name, or null for every category
     * @param event one {@link AuditEvent} name, or null for every event
     * @throws ApiProblemException 400 {@code audit-range-invalid} for a broken window, 400 for an unknown category
     *         or event name or an out-of-bounds page
     */
    @Transactional(readOnly = true)
    public AuditEventPageView list(LocalDate from, LocalDate to, String category, String event, UUID actorId,
            String subjectType, UUID subjectId, Integer page, Integer size) {
        AuditRange range = AuditRange.of(from, to);
        int pageNumber = page == null ? 0 : page;
        int pageSize = size == null ? DEFAULT_PAGE_SIZE : size;
        if (pageNumber < 0 || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw invalid("page must be 0 or more and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        String categoryName = requireKnownCategory(category);
        String eventName = requireKnownEvent(event);
        TenantId tenant = TenantContext.requireTenantId();

        long total = jdbc.sql(COUNT)
                .params(filters(tenant, range, categoryName, eventName, actorId, subjectType, subjectId))
                .query(Long.class)
                .single();
        List<AuditEventView> items = jdbc.sql(PAGE)
                .params(filters(tenant, range, categoryName, eventName, actorId, subjectType, subjectId))
                .param("limit", pageSize)
                .param("offset", (long) pageNumber * pageSize)
                .query(AuditQueryService::row)
                .list();
        int totalPages = (int) ((total + pageSize - 1) / pageSize);
        return new AuditEventPageView(items, pageNumber, pageSize, total, totalPages);
    }

    /**
     * How many audited acts one member performed, by category and over which window.
     *
     * <p>It answers a staff member's own access request and nothing else, which is why it counts rather than lists:
     * an audit row names the people who were acted on as well as the person who acted, and an access request is
     * about the requester. Guarded by {@code DSR_HANDLE} beside {@code AUDIT_READ}, both of which an
     * administrator holds, so the pack needs no new permission.
     */
    @PreAuthorize("hasAnyAuthority('PERM_AUDIT_READ', 'PERM_DSR_HANDLE')")
    @Transactional(readOnly = true)
    public List<ActorActivity> actorActivity(TenantId tenant, UUID actorUserId) {
        return jdbc.sql("""
                select category, count(*) as row_count, min(occurred_at) as earliest_at,
                       max(occurred_at) as latest_at
                  from audit_events
                 where restaurant_id = :restaurantId and actor_user_id = :actorUserId
                 group by category
                 order by category
                """)
                .param("restaurantId", tenant.value())
                .param("actorUserId", actorUserId)
                .query((rs, rowNumber) -> new ActorActivity(AuditCategory.valueOf(rs.getString("category")),
                        rs.getLong("row_count"), instant(rs, "earliest_at"),
                        instant(rs, "latest_at")))
                .list();
    }

    /** One category of one member's audited acts: how many, and the window they fall in. */
    public record ActorActivity(AuditCategory category, long rowCount, Instant earliestAt, Instant latestAt) {
    }

    private static Map<String, Object> filters(TenantId tenant, AuditRange range, String category, String event,
            UUID actorId, String subjectType, UUID subjectId) {
        Map<String, Object> params = new HashMap<>();
        params.put("restaurantId", tenant.value());
        params.put("start", range.start());
        params.put("until", range.until());
        params.put("category", category);
        params.put("event", event);
        params.put("actorId", actorId);
        params.put("subjectType", subjectType);
        params.put("subjectId", subjectId);
        return params;
    }

    private static AuditEventView row(ResultSet rs, int rowNumber) throws SQLException {
        UUID actorId = rs.getObject("actor_user_id", UUID.class);
        AuditActorView actor = actorId == null
                ? null
                : new AuditActorView(actorId, rs.getString("actor_display_name"), roles(rs.getArray("actor_roles")));
        UUID grantId = rs.getObject("override_grant_id", UUID.class);
        AuditOverrideApprovalView approval = grantId == null
                ? null
                : new AuditOverrideApprovalView(grantId, rs.getObject("granted_by", UUID.class),
                        rs.getString("manager_display_name"));
        return new AuditEventView(
                rs.getObject("id", UUID.class),
                rs.getTimestamp("occurred_at").toInstant(),
                rs.getString("event"),
                rs.getString("category"),
                rs.getString("source"),
                actor,
                rs.getString("subject_type"),
                rs.getObject("subject_id", UUID.class),
                rs.getString("subject_label"),
                details(rs.getString("details")),
                approval,
                rs.getString("request_id"));
    }

    private static List<String> roles(Array stored) throws SQLException {
        if (stored == null) {
            return List.of();
        }
        String[] names = (String[]) stored.getArray();
        return names == null ? List.of() : Arrays.stream(names).sorted().toList();
    }

    private static Map<String, Object> details(String document) {
        if (document == null || document.isBlank()) {
            return Map.of();
        }
        try {
            return JSON.readValue(document, DETAILS);
        } catch (JacksonException e) {
            // A row the database accepted as jsonb cannot fail to parse; treating it as empty is still better
            // than failing a whole page of the trail over one row.
            return Map.of();
        }
    }

    private static String requireKnownCategory(String category) {
        if (category == null || category.isBlank()) {
            return null;
        }
        for (AuditCategory known : AuditCategory.values()) {
            if (known.name().equals(category)) {
                return category;
            }
        }
        throw invalid("category is not one of the audit categories.");
    }

    private static String requireKnownEvent(String event) {
        if (event == null || event.isBlank()) {
            return null;
        }
        return AuditEvent.parse(event)
                .map(AuditEvent::name)
                .orElseThrow(() -> invalid("event is not one of the audit event names."));
    }

    private static ApiProblemException invalid(String detail) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, detail);
    }

    /**
     * One {@code timestamptz} as an instant, or null. The driver cannot hand back an {@link java.time.Instant}
     * directly -- {@code getObject(column, Instant.class)} throws "conversion not supported" at the first row --
     * so every timestamp here is read as an {@code OffsetDateTime} first, which is the house convention.
     */
    private static java.time.Instant instant(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        java.time.OffsetDateTime value = row.getObject(column, java.time.OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}