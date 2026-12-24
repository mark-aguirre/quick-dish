package ph.quickdish.api.audit;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.observability.RequestIdFilter;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.identity.CurrentStaff;
import ph.quickdish.api.identity.StaffRole;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes the record of a sensitive act. Every feature that performs one depends on this type, {@link AuditEvent}
 * and {@link AuditDetails}, and on nothing else of this package: there is no entity and no repository here, so a
 * caller in another feature has nothing of ours to import that the module boundary would refuse, which is how
 * {@code reports} solved the same problem.
 *
 * <p><strong>A row is written in the same transaction as the act it records</strong>, and a failed insert fails the
 * act. There is no try/catch and no best effort: the only ways this insert can fail are an event name the check
 * constraint refuses, which is a programming error that must not reach production, and a database that is already
 * failing the business write. An unaudited price change is exactly the outcome this exists to remove.
 *
 * <p>The specialised money trails stay the systems of record for money. A row here names the act, the actor, the
 * roles they held at that moment and the subject; the financial detail stays in {@code order_staff_actions},
 * {@code order_refunds}, {@code tab_staff_actions}, {@code receipt_prints} and {@code staff_change_events}, and
 * {@code details} points at the row rather than restating it.
 */
@Component
public class AuditTrail {

    private static final Logger LOG = LoggerFactory.getLogger(AuditTrail.class);

    private static final String INSERT = """
            insert into audit_events (
                id, restaurant_id, occurred_at, actor_user_id, actor_roles, source, event, category,
                subject_type, subject_id, subject_label, details, override_grant_id, client_request_id, request_id)
            values (
                :id, :restaurantId, :occurredAt, :actorUserId, string_to_array(:actorRoles, ','), :source, :event,
                :category, :subjectType, :subjectId, :subjectLabel, cast(:details as jsonb), :overrideGrantId,
                :clientRequestId, :requestId)
            """;

    /**
     * The actorless row. The role array is the literal {@code '{}'} rather than a parameter, because an empty
     * array is the whole point of it and {@code string_to_array} of an empty string is not worth depending on.
     */
    private static final String INSERT_SYSTEM = """
            insert into audit_events (
                id, restaurant_id, occurred_at, actor_user_id, actor_roles, source, event, category,
                subject_type, subject_id, subject_label, details, override_grant_id, client_request_id, request_id)
            values (
                :id, :restaurantId, :occurredAt, null, '{}'::text[], :source, :event,
                :category, :subjectType, :subjectId, :subjectLabel, cast(:details as jsonb), null, null, null)
            """;

    /**
     * The one read of the trail another feature makes. The three override rows carry a null
     * {@code client_request_id} on purpose (§6), so the key a grant was minted under lives in its details, and
     * this is where a replayed request finds the grant it already has.
     */
    private static final String FIND_GRANTED_OVERRIDE = """
            select subject_id from audit_events
            where restaurant_id = :restaurantId
              and event = 'MANAGER_OVERRIDE_GRANTED'
              and details ->> 'clientRequestId' = :clientRequestId
            limit 1
            """;

    /**
     * What one act already recorded under a request key. It is the replay read for the few acts whose own table
     * carries no idempotency column: everything that has one reads that column instead, which is cheaper and
     * stays inside its own feature.
     */
    private static final String FIND_SUBJECT = """
            select subject_id from audit_events
            where restaurant_id = :restaurantId and event = :event and client_request_id = :clientRequestId
            limit 1
            """;

    /** A subject label is written by the server from its own records; the column refuses control characters. */
    private static final int MAX_LABEL = 120;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;
    private final Clock clock;

    AuditTrail(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Records one act of the signed-in member, in the caller's transaction.
     *
     * @param subjectId the id of the thing acted on, or null for an act that names the restaurant
     * @param subjectLabel how the subject was named at that moment, from the server's own records; never request
     *        text and never a diner's name
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditEvent event, UUID subjectId, String subjectLabel, AuditDetails details) {
        record(event, subjectId, subjectLabel, details, null, null);
    }

    /**
     * Records one act of the signed-in member, in the caller's transaction, naming the request key it came from
     * and the manager's grant that authorised it.
     *
     * @param clientRequestId the console's idempotency key for the act, or null when it carries none. Uniqueness
     *        is per restaurant, key and event name, so one request may write its business row and the
     *        {@code MANAGER_OVERRIDE_USED} row beside it while a double tap still writes nothing twice
     * @param overrideGrantId the grant spent on this act, or null when the actor held the permission outright
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditEvent event, UUID subjectId, String subjectLabel, AuditDetails details,
            UUID clientRequestId, UUID overrideGrantId) {
        write(event, subjectId, subjectLabel, details, clientRequestId, overrideGrantId);
    }

    /**
     * Records one act in a transaction of its own, which commits whether or not the caller's does.
     *
     * <p>Two acts need it. A report export streams outside any request transaction, so there is nothing to join,
     * and the row is written before the first byte so a download that was started is recorded even if the client
     * aborts. A refused override has to survive the rollback of the act it refused, which is the only evidence
     * that someone tried.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordSeparately(AuditEvent event, UUID subjectId, String subjectLabel, AuditDetails details,
            UUID overrideGrantId) {
        write(event, subjectId, subjectLabel, details, null, overrideGrantId);
    }

    /**
     * The grant a {@code MANAGER_OVERRIDE_GRANTED} row already minted for this request key, if any, so a replayed
     * key answers with the grant it has instead of minting a second one.
     */
    @Transactional(readOnly = true)
    public Optional<UUID> grantedOverrideFor(UUID clientRequestId) {
        return jdbc.sql(FIND_GRANTED_OVERRIDE)
                .param("restaurantId", TenantContext.requireTenantId().value())
                .param("clientRequestId", clientRequestId.toString())
                .query(UUID.class)
                .optional();
    }

    /**
     * What this act already recorded under this request key, if anything, so a replayed write answers with the
     * row it already wrote instead of writing a second one. The trail's own key is
     * {@code (restaurant, client_request_id, event)}, so there is at most one.
     *
     * <p>It is for the few acts whose own table has no idempotency column — a register's name, a member's
     * terminal code — and never a substitute for one: a write that can carry a {@code client_request_id} column
     * carries it.
     *
     * @return the subject the act named, or empty when this key recorded no such act
     */
    @Transactional(readOnly = true)
    public Optional<UUID> subjectOf(AuditEvent event, UUID clientRequestId) {
        Objects.requireNonNull(event, "event");
        if (clientRequestId == null) {
            return Optional.empty();
        }
        return jdbc.sql(FIND_SUBJECT)
                .param("restaurantId", TenantContext.requireTenantId().value())
                .param("event", event.name())
                .param("clientRequestId", clientRequestId)
                .query(UUID.class)
                .optional();
    }

    /**
     * Records one act a scheduler performed, in the caller's transaction, against the tenant it names.
     *
     * <p>{@link #write} cannot do it: it hardcodes {@link AuditSource#STAFF_CONSOLE} and reads
     * {@link CurrentStaff#current()}, which throws with no request bound. The row carries
     * {@code source = SYSTEM}, a null actor and an <strong>empty</strong> role array, because the scheduler held
     * no roles and a placeholder role would make the trail state something that was not true;
     * {@code V37} widened {@code audit_events_actor_roles_valid} by exactly that much. The tenant is passed rather
     * than read from a request, so the caller binds it explicitly.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSystem(TenantId tenant, AuditEvent event, UUID subjectId, String subjectLabel,
            AuditDetails details) {
        Objects.requireNonNull(tenant, "tenant");
        try {
            jdbc.sql(INSERT_SYSTEM)
                    .param("id", UUID.randomUUID())
                    .param("restaurantId", tenant.value())
                    .param("occurredAt", clock.instant().atOffset(ZoneOffset.UTC))
                    .param("source", AuditSource.SYSTEM.name())
                    .param("event", event.name())
                    .param("category", event.category().name())
                    .param("subjectType", event.subjectType().name())
                    .param("subjectId", subjectId)
                    .param("subjectLabel", label(subjectLabel))
                    .param("details", document(event, details))
                    .update();
        } catch (RuntimeException e) {
            LOG.error("System audit row refused event={} restaurantId={}", event, tenant.value(), e);
            throw e;
        }
    }

    private void write(AuditEvent event, UUID subjectId, String subjectLabel, AuditDetails details,
            UUID clientRequestId, UUID overrideGrantId) {
        CurrentStaff actor = CurrentStaff.current();
        TenantId tenant = TenantContext.requireTenantId();
        try {
            jdbc.sql(INSERT)
                    .param("id", UUID.randomUUID())
                    .param("restaurantId", tenant.value())
                    .param("occurredAt", clock.instant().atOffset(ZoneOffset.UTC))
                    .param("actorUserId", actor.userId())
                    .param("actorRoles", roleNames(actor))
                    .param("source", AuditSource.STAFF_CONSOLE.name())
                    .param("event", event.name())
                    .param("category", event.category().name())
                    .param("subjectType", event.subjectType().name())
                    .param("subjectId", subjectId)
                    .param("subjectLabel", label(subjectLabel))
                    .param("details", document(event, details))
                    .param("overrideGrantId", overrideGrantId)
                    .param("clientRequestId", clientRequestId)
                    .param("requestId", MDC.get(RequestIdFilter.MDC_KEY))
                    .update();
        } catch (RuntimeException e) {
            LOG.error("Audit row refused event={} restaurantId={}", event, tenant.value(), e);
            throw e;
        }
    }

    /** The roles the actor held at this moment, sorted, as a Postgres array literal's elements. */
    private static String roleNames(CurrentStaff actor) {
        return actor.roles().stream().map(StaffRole::name).sorted().collect(Collectors.joining(","));
    }

    /**
     * Serialises the declared facts. An empty document is {@code {}}, which is what the column defaults to, and
     * the 4096-byte cap is the database's: nothing this builds can approach it, and a future event that did would
     * be refused rather than quietly truncated.
     */
    private static String document(AuditEvent event, AuditDetails details) {
        if (details == null) {
            return "{}";
        }
        if (details.event() != null && details.event() != event) {
            throw new IllegalArgumentException(
                    "Audit details were built for " + details.event() + ", not " + event);
        }
        Map<String, Object> values = details.values();
        if (values.isEmpty()) {
            return "{}";
        }
        try {
            return JSON.writeValueAsString(values);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Audit details are not serialisable for " + event, e);
        }
    }

    private static String label(String subjectLabel) {
        if (subjectLabel == null) {
            return null;
        }
        String printable = subjectLabel.replaceAll("\\p{Cntrl}", " ").strip();
        if (printable.isEmpty()) {
            return null;
        }
        return printable.length() <= MAX_LABEL ? printable : printable.substring(0, MAX_LABEL);
    }
}
