package ph.quickdish.api.privacy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.FulfilmentAction;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.ReasonCode;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.RequestChannel;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.RequestKind;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.SubjectKind;
import ph.quickdish.api.privacy.DataSubjectRequestEnums.VerificationMethod;

/**
 * The register's own rows: {@code data_subject_requests} and the claims each request is bound to.
 *
 * <p>Hand-written SQL and no entity, which is the {@code audit} and {@code reports} precedent: the table is
 * append-mostly, every transition it allows is named by a check constraint and a {@code before update} trigger, and
 * an entity with setters would be a second, weaker statement of the same state machine. Every statement here
 * carries {@code restaurant_id = :tenant}.
 */
@Component
class DataSubjectRequestStore {

    /** How long a note may be. The column is 1000 and a merged note is truncated to it rather than refused. */
    static final int NOTE_MAX = 1000;

    private static final String COLUMNS = """
            select id, subject_kind, request_kind, channel, state, requester_name, requester_contact_masked,
                   requester_contact_key_version, requester_contact_nonce, requester_contact_ciphertext,
                   contact_purged_at, subject_user_id, received_by, received_at, due_at, verification_method,
                   verified_by, verified_at, fulfilment_action, closed_by, closed_at, reason_code, eligible_at,
                   note, client_request_id
              from data_subject_requests
            """;

    private final JdbcClient jdbc;

    DataSubjectRequestStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** One stored request, exactly as the table holds it. The contact is still sealed here. */
    record Row(UUID id, SubjectKind subjectKind, RequestKind requestKind, RequestChannel channel,
            DataSubjectRequestState state, String requesterName, String requesterContactMasked,
            EncryptedValue sealedContact, Instant contactPurgedAt, UUID subjectUserId, UUID receivedBy,
            Instant receivedAt, Instant dueAt, VerificationMethod verificationMethod, UUID verifiedBy,
            Instant verifiedAt, FulfilmentAction fulfilmentAction, UUID closedBy, Instant closedAt,
            ReasonCode reasonCode, Instant eligibleAt, String note, UUID clientRequestId) {
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void insert(TenantId tenant, UUID id, UUID clientRequestId, SubjectKind subjectKind, RequestKind requestKind,
            RequestChannel channel, String requesterName, String maskedContact, EncryptedValue sealedContact,
            UUID subjectUserId, UUID receivedBy, Instant receivedAt, Instant dueAt, String note) {
        jdbc.sql("""
                insert into data_subject_requests (
                    id, restaurant_id, subject_kind, request_kind, channel, state, requester_name,
                    requester_contact_masked, requester_contact_key_version, requester_contact_nonce,
                    requester_contact_ciphertext, subject_user_id, received_by, received_at, due_at, note,
                    client_request_id)
                values (
                    :id, :tenant, :subjectKind, :requestKind, :channel, 'RECEIVED', :requesterName,
                    :masked, :keyVersion, :nonce, :ciphertext, :subjectUserId, :receivedBy, :receivedAt,
                    :dueAt, :note, :clientRequestId)
                """)
                .param("id", id)
                .param("tenant", tenant.value())
                .param("subjectKind", subjectKind.name())
                .param("requestKind", requestKind.name())
                .param("channel", channel.name())
                .param("requesterName", requesterName)
                .param("masked", maskedContact)
                .param("keyVersion", sealedContact.keyVersion())
                .param("nonce", sealedContact.nonce())
                .param("ciphertext", sealedContact.ciphertext())
                .param("subjectUserId", subjectUserId)
                .param("receivedBy", receivedBy)
                .param("receivedAt", receivedAt.atOffset(ZoneOffset.UTC))
                .param("dueAt", dueAt.atOffset(ZoneOffset.UTC))
                .param("note", note)
                .param("clientRequestId", clientRequestId)
                .update();
    }

    @Transactional(readOnly = true)
    Optional<Row> find(TenantId tenant, UUID requestId) {
        return jdbc.sql(COLUMNS + " where restaurant_id = :tenant and id = :requestId")
                .param("tenant", tenant.value())
                .param("requestId", requestId)
                .query(DataSubjectRequestStore::row)
                .optional();
    }

    /** The request a replayed key already created, so the same key answers with it instead of creating a second. */
    @Transactional(readOnly = true)
    Optional<Row> findByClientRequestId(TenantId tenant, UUID clientRequestId) {
        return jdbc.sql(COLUMNS + " where restaurant_id = :tenant and client_request_id = :clientRequestId")
                .param("tenant", tenant.value())
                .param("clientRequestId", clientRequestId)
                .query(DataSubjectRequestStore::row)
                .optional();
    }

    /**
     * One page of the register, overdue first and then by due date, which is the order the queue is worked in. An
     * open request whose due date has passed sorts above every other, whatever its state.
     */
    @Transactional(readOnly = true)
    List<Row> page(TenantId tenant, DataSubjectRequestState state, SubjectKind subjectKind, Instant now,
            int limit, long offset) {
        return jdbc.sql(COLUMNS + """
                 where restaurant_id = :tenant
                   and (cast(:state as text) is null or state = cast(:state as text))
                   and (cast(:subjectKind as text) is null or subject_kind = cast(:subjectKind as text))
                 order by case when closed_at is null and due_at < :now then 0 else 1 end,
                          due_at, received_at desc, id desc
                 limit :limit offset :offset
                """)
                .param("tenant", tenant.value())
                .param("state", state == null ? null : state.name())
                .param("subjectKind", subjectKind == null ? null : subjectKind.name())
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .param("offset", offset)
                .query(DataSubjectRequestStore::row)
                .list();
    }

    @Transactional(readOnly = true)
    long count(TenantId tenant, DataSubjectRequestState state, SubjectKind subjectKind) {
        return jdbc.sql("""
                select count(*) from data_subject_requests
                 where restaurant_id = :tenant
                   and (cast(:state as text) is null or state = cast(:state as text))
                   and (cast(:subjectKind as text) is null or subject_kind = cast(:subjectKind as text))
                """)
                .param("tenant", tenant.value())
                .param("state", state == null ? null : state.name())
                .param("subjectKind", subjectKind == null ? null : subjectKind.name())
                .query(Long.class)
                .single();
    }

    /**
     * Moves a {@code RECEIVED} request to {@code IDENTITY_VERIFIED}. The state is in the where clause, so two
     * administrators racing produce one winner and the loser reads the state back and refuses.
     *
     * @return true when this call verified the request
     */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean verify(TenantId tenant, UUID requestId, VerificationMethod method, UUID verifiedBy, Instant at,
            String note) {
        return jdbc.sql("""
                update data_subject_requests
                   set state = 'IDENTITY_VERIFIED', verification_method = :method, verified_by = :verifiedBy,
                       verified_at = :at, note = :note
                 where restaurant_id = :tenant and id = :requestId and state = 'RECEIVED'
                """)
                .param("tenant", tenant.value())
                .param("requestId", requestId)
                .param("method", method.name())
                .param("verifiedBy", verifiedBy)
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("note", note)
                .update() == 1;
    }

    /** Closes a verified request as fulfilled, naming the action that answered it. */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean fulfil(TenantId tenant, UUID requestId, FulfilmentAction action, UUID closedBy, Instant at,
            String note) {
        return jdbc.sql("""
                update data_subject_requests
                   set state = 'FULFILLED', fulfilment_action = :action, closed_by = :closedBy, closed_at = :at,
                       note = :note
                 where restaurant_id = :tenant and id = :requestId and state = 'IDENTITY_VERIFIED'
                """)
                .param("tenant", tenant.value())
                .param("requestId", requestId)
                .param("action", action.name())
                .param("closedBy", closedBy)
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("note", note)
                .update() == 1;
    }

    /**
     * Closes an open request without fulfilling it. {@code eligibleAt} is the date the evidence a refused deletion
     * asked about is destroyed automatically, which is what turns a lawful refusal into an answer.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean close(TenantId tenant, UUID requestId, DataSubjectRequestState state, ReasonCode reasonCode,
            Instant eligibleAt, UUID closedBy, Instant at, String note) {
        return jdbc.sql("""
                update data_subject_requests
                   set state = :state, reason_code = :reasonCode, eligible_at = :eligibleAt, closed_by = :closedBy,
                       closed_at = :at, note = :note
                 where restaurant_id = :tenant and id = :requestId
                   and state in ('RECEIVED', 'IDENTITY_VERIFIED')
                """)
                .param("tenant", tenant.value())
                .param("requestId", requestId)
                .param("state", state.name())
                .param("reasonCode", reasonCode.name())
                .param("eligibleAt", eligibleAt == null ? null : eligibleAt.atOffset(ZoneOffset.UTC))
                .param("closedBy", closedBy)
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("note", note)
                .update() == 1;
    }

    /** Binds a request to the claims it is about. Append-only, and a claim linked twice is accepted once. */
    @Transactional(propagation = Propagation.MANDATORY)
    void linkClaims(TenantId tenant, UUID requestId, List<UUID> claimIds, UUID linkedBy, Instant at) {
        for (UUID claimId : claimIds) {
            jdbc.sql("""
                    insert into dsr_claim_links (restaurant_id, request_id, claim_id, linked_by, linked_at)
                    values (:tenant, :requestId, :claimId, :linkedBy, :at)
                    on conflict do nothing
                    """)
                    .param("tenant", tenant.value())
                    .param("requestId", requestId)
                    .param("claimId", claimId)
                    .param("linkedBy", linkedBy)
                    .param("at", at.atOffset(ZoneOffset.UTC))
                    .update();
        }
    }

    @Transactional(readOnly = true)
    List<UUID> linkedClaimIds(TenantId tenant, UUID requestId) {
        return jdbc.sql("""
                select claim_id from dsr_claim_links
                 where restaurant_id = :tenant and request_id = :requestId
                 order by linked_at, claim_id
                """)
                .param("tenant", tenant.value())
                .param("requestId", requestId)
                .query(UUID.class)
                .list();
    }

    /**
     * Destroys the requester's contact on requests closed longer ago than the register's own retention period, and
     * keeps everything that proves the request was handled: the dates, the kind, the state and the outcome. It is
     * the one change the closed-request trigger still permits.
     *
     * @return how many contacts this call destroyed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    int purgeContacts(TenantId tenant, Instant closedBefore, Instant now, int limit) {
        return jdbc.sql("""
                update data_subject_requests
                   set requester_contact_masked = null,
                       requester_contact_key_version = null,
                       requester_contact_nonce = null,
                       requester_contact_ciphertext = null,
                       contact_purged_at = :now
                 where restaurant_id = :tenant
                   and id in (
                       select id from data_subject_requests
                        where restaurant_id = :tenant
                          and contact_purged_at is null
                          and closed_at is not null
                          and closed_at < :closedBefore
                        order by closed_at
                        limit :limit)
                """)
                .param("tenant", tenant.value())
                .param("closedBefore", closedBefore.atOffset(ZoneOffset.UTC))
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .update();
    }

    /** Merges an intake note with what a later step recorded, truncated to the column rather than refused. */
    static String mergeNote(String existing, String addition) {
        if (addition == null || addition.isBlank()) {
            return existing;
        }
        String merged = existing == null || existing.isBlank() ? addition.strip()
                : existing + "\n" + addition.strip();
        String printable = merged.replaceAll("[\\p{Cntrl}&&[^\n]]", " ");
        return printable.length() <= NOTE_MAX ? printable : printable.substring(0, NOTE_MAX);
    }

    private static Row row(ResultSet rs, int rowNumber) throws SQLException {
        byte[] ciphertext = rs.getBytes("requester_contact_ciphertext");
        return new Row(rs.getObject("id", UUID.class),
                SubjectKind.valueOf(rs.getString("subject_kind")),
                RequestKind.valueOf(rs.getString("request_kind")),
                RequestChannel.valueOf(rs.getString("channel")),
                DataSubjectRequestState.valueOf(rs.getString("state")),
                rs.getString("requester_name"),
                rs.getString("requester_contact_masked"),
                ciphertext == null ? null : new EncryptedValue(rs.getInt("requester_contact_key_version"),
                        rs.getBytes("requester_contact_nonce"), ciphertext),
                instant(rs, "contact_purged_at"),
                rs.getObject("subject_user_id", UUID.class),
                rs.getObject("received_by", UUID.class),
                instant(rs, "received_at"),
                instant(rs, "due_at"),
                enumOrNull(rs.getString("verification_method"), VerificationMethod::valueOf),
                rs.getObject("verified_by", UUID.class),
                instant(rs, "verified_at"),
                enumOrNull(rs.getString("fulfilment_action"), FulfilmentAction::valueOf),
                rs.getObject("closed_by", UUID.class),
                instant(rs, "closed_at"),
                enumOrNull(rs.getString("reason_code"), ReasonCode::valueOf),
                instant(rs, "eligible_at"),
                rs.getString("note"),
                rs.getObject("client_request_id", UUID.class));
    }

    private static <T> T enumOrNull(String stored, java.util.function.Function<String, T> parse) {
        return stored == null ? null : parse.apply(stored);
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