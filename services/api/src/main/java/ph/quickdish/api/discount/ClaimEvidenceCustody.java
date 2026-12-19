package ph.quickdish.api.discount;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Custody of what a statutory claim holds about a person: the consent recorded with it, the evidence destroyed
 * under the retention policy, and the corrections recorded against it.
 *
 * <p>It is the port the privacy program writes claim rows through, and it exists because a <em>write</em> to
 * another feature's table is exactly the coupling the module boundary exists to stop. Everything here is
 * hand-written SQL rather than the entity, because the two write paths are the two shapes the replaced
 * {@code enforce_statutory_claim_transition} trigger permits on a terminal claim, and this is the one place that
 * knows them.
 *
 * <p><strong>What it cannot do, stated as code.</strong> There is no method here that writes to
 * {@code calculation_snapshots}, {@code receipts}, {@code payments}, {@code order_refunds}, {@code z_reads} or
 * {@code audit_events}, and no method that deletes a claim. A purge destroys the identity and keeps the
 * transaction: the type, the masked reference, the decision, the actor and every centavo stay for ever, because
 * they are the register a BIR examiner reads to test a claimed deduction. The guarantee is structural, not
 * procedural.
 */
@Service
public class ClaimEvidenceCustody {

    private static final Logger LOG = LoggerFactory.getLogger(ClaimEvidenceCustody.class);

    /** Why evidence was destroyed, as {@code statutory_claims.evidence_purge_reason} records it. */
    public enum PurgeReason {
        RETENTION,
        REQUEST,
        CONSENT_WITHDRAWN
    }

    /** Which field a correction was recorded for. */
    public enum CorrectionField {
        CUSTOMER_NAME,
        ID_REFERENCE
    }

    private final ClaimEvidenceCipher cipher;
    private final AuditTrail audit;
    private final JdbcClient jdbc;

    ClaimEvidenceCustody(ClaimEvidenceCipher cipher, AuditTrail audit, JdbcClient jdbc) {
        this.cipher = cipher;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------------------------------- consent

    /**
     * The acknowledgement to record with one claim. The notice version is stored as the client sent it: it is a
     * record of what a person was actually shown, not an assertion the server re-checks, so a later publication
     * must not restate it.
     */
    public record Consent(String noticeVersion, ClaimConsentChannel channel, UUID recordedBy) {
    }

    /** The acknowledgement recorded with one claim, as a register or an access pack reads it back. */
    public record ConsentRecord(String noticeVersion, boolean acknowledged, ClaimConsentChannel channel,
            Instant givenAt, UUID recordedBy, Instant withdrawnAt) {
    }

    /**
     * Writes the consent row of one claim, in the claim's own transaction, so a claim with no consent record
     * cannot exist after the restaurant's cutoff. {@code MANDATORY}: there is no path on which the consent commits
     * without the claim or the claim without the consent.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordConsent(TenantId tenant, UUID claimId, Consent consent, Instant now) {
        jdbc.sql("""
                insert into claim_consents (
                    id, restaurant_id, claim_id, notice_version, acknowledged, channel, recorded_by, given_at)
                values (
                    :id, :tenant, :claimId, :noticeVersion, :acknowledged, :channel, :recordedBy, :givenAt)
                """)
                .param("id", UUID.randomUUID())
                .param("tenant", tenant.value())
                .param("claimId", claimId)
                .param("noticeVersion", consent.noticeVersion())
                .param("acknowledged", consent.channel().acknowledged())
                .param("channel", consent.channel().name())
                .param("recordedBy", consent.recordedBy())
                .param("givenAt", now.atOffset(ZoneOffset.UTC))
                .update();
    }

    /** The consent recorded with one claim, or empty for a claim taken before the program began. */
    @Transactional(readOnly = true)
    public Optional<ConsentRecord> consentOf(TenantId tenant, UUID claimId) {
        return jdbc.sql("""
                select notice_version, acknowledged, channel, given_at, recorded_by, withdrawn_at
                  from claim_consents
                 where restaurant_id = :tenant and claim_id = :claimId
                """)
                .param("tenant", tenant.value())
                .param("claimId", claimId)
                .query((row, number) -> new ConsentRecord(row.getString("notice_version"),
                        row.getBoolean("acknowledged"),
                        ClaimConsentChannel.valueOf(row.getString("channel")),
                        instant(row, "given_at"), row.getObject("recorded_by", UUID.class),
                        instant(row, "withdrawn_at")))
                .optional();
    }

    /** How many claims this restaurant holds with no consent record, which is its pre-program history. */
    @Transactional(readOnly = true)
    public long claimsWithoutConsentCount(TenantId tenant) {
        return count("""
                select count(*) from statutory_claims c
                 where c.restaurant_id = :tenant
                   and not exists (select 1 from claim_consents k
                                    where k.restaurant_id = c.restaurant_id and k.claim_id = c.id)
                """, tenant);
    }

    /** How many claims have had their evidence destroyed under the retention policy. */
    @Transactional(readOnly = true)
    public long claimsWithPurgedEvidenceCount(TenantId tenant) {
        return count("""
                select count(*) from statutory_claims
                 where restaurant_id = :tenant and evidence_purged_at is not null
                """, tenant);
    }

    // --------------------------------------------------------------------------------------------- claims

    /**
     * One claim as the register reads it: everything that is kept for ever, plus what happened to the two columns
     * that are not. It carries no name and no full identification number.
     */
    public record ClaimRecord(UUID claimId, StatutoryClaimType type, StatutoryClaimStatus status, String idType,
            String idReferenceMasked, Instant submittedAt, Instant decidedAt, UUID decidedBy,
            String rejectionReason, Instant evidencePurgedAt, Instant evidenceCorrectedAt,
            Instant evidenceAnnotatedAt, String orderNumber, String shareDocumentNumber) {

        /** Whether the name and the identification number are still held. */
        public boolean evidenceHeld() {
            return evidencePurgedAt == null;
        }
    }

    /** One claim as an access request is answered about it, with the sealed evidence opened. */
    public record OpenedClaim(ClaimRecord claim, String customerName, String idReference, long discountCentavos,
            long payableCentavos) {
    }

    private static final String CLAIM_COLUMNS = """
            select c.id, c.claim_type, c.status, c.id_type, c.id_reference_masked, c.submitted_at, c.decided_at,
                   c.decided_by, c.rejection_reason, c.evidence_purged_at, c.evidence_corrected_at,
                   c.evidence_annotated_at, o.order_number, s.payment_reference as document_number
              from statutory_claims c
              left join orders o on o.restaurant_id = c.restaurant_id and o.id = c.order_id
              left join tab_shares s on s.restaurant_id = c.restaurant_id and s.id = c.tab_share_id
            """;

    /**
     * The claims a request names, in submission order. Every id is resolved inside this restaurant, so a caller
     * that passes a foreign id gets fewer rows back than it asked for and the caller refuses the whole call.
     */
    @Transactional(readOnly = true)
    public List<ClaimRecord> claimsByIds(TenantId tenant, List<UUID> claimIds) {
        if (claimIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(CLAIM_COLUMNS + " where c.restaurant_id = :tenant and c.id in (:claimIds)"
                        + " order by c.submitted_at, c.id")
                .param("tenant", tenant.value())
                .param("claimIds", claimIds)
                .query(ClaimEvidenceCustody::claimRecord)
                .list();
    }

    /**
     * The claims a staff member searches with the requester in front of them. The range is restaurant-local and the
     * mask is matched as a suffix of the stored mask, never as a free-text search over the column: the right
     * records are identified from the card in the person's hand, not by reading the evidence on file.
     */
    @Transactional(readOnly = true)
    public List<ClaimRecord> search(TenantId tenant, LocalDate from, LocalDate to, StatutoryClaimType claimType,
            String maskedReference, int limit, long offset) {
        return jdbc.sql(CLAIM_COLUMNS + """
                 where c.restaurant_id = :tenant
                   and c.submitted_at >= :from and c.submitted_at < :to
                   and (cast(:claimType as text) is null or c.claim_type = cast(:claimType as text))
                   and (cast(:mask as text) is null or c.id_reference_masked like '%' || cast(:mask as text))
                 order by c.submitted_at desc, c.id desc
                 limit :limit offset :offset
                """)
                .param("tenant", tenant.value())
                .param("from", startOfBusinessDay(from))
                .param("to", startOfBusinessDay(to.plusDays(1)))
                .param("claimType", claimType == null ? null : claimType.name())
                .param("mask", maskedReference)
                .param("limit", limit)
                .param("offset", offset)
                .query(ClaimEvidenceCustody::claimRecord)
                .list();
    }

    /** How many claims the same search matches, for the page's total. */
    @Transactional(readOnly = true)
    public long searchCount(TenantId tenant, LocalDate from, LocalDate to, StatutoryClaimType claimType,
            String maskedReference) {
        return jdbc.sql("""
                select count(*) from statutory_claims c
                 where c.restaurant_id = :tenant
                   and c.submitted_at >= :from and c.submitted_at < :to
                   and (cast(:claimType as text) is null or c.claim_type = cast(:claimType as text))
                   and (cast(:mask as text) is null or c.id_reference_masked like '%' || cast(:mask as text))
                """)
                .param("tenant", tenant.value())
                .param("from", startOfBusinessDay(from))
                .param("to", startOfBusinessDay(to.plusDays(1)))
                .param("claimType", claimType == null ? null : claimType.name())
                .param("mask", maskedReference)
                .query(Long.class)
                .single();
    }

    /**
     * The claims an access pack answers about, with the name and the identification number decrypted. This is the
     * only read in the product that opens both, and the caller records it in the trail.
     *
     * <p>A claim whose evidence has already been purged is returned with both fields null and its purge date
     * intact, which is a complete and true answer to an access request rather than a gap in one.
     */
    @Transactional(readOnly = true)
    public List<OpenedClaim> openForAccessPack(TenantId tenant, List<UUID> claimIds) {
        List<OpenedClaim> opened = new java.util.ArrayList<>();
        for (ClaimRecord claim : claimsByIds(tenant, claimIds)) {
            Sealed sealed = sealedEvidence(tenant, claim.claimId());
            Amounts amounts = amounts(tenant, claim.claimId());
            opened.add(new OpenedClaim(claim,
                    sealed.name() == null ? null : cipher.openName(tenant, claim.claimId(), sealed.name()),
                    sealed.idReference() == null ? null
                            : cipher.openIdReference(tenant, claim.claimId(), sealed.idReference()),
                    amounts.discountCentavos(), amounts.payableCentavos()));
        }
        return List.copyOf(opened);
    }

    // ---------------------------------------------------------------------------------------------- purge

    /**
     * Destroys the evidence of one bounded batch of this restaurant's claims whose retention period has run.
     *
     * <p>The two selections are a single indexed range each, because {@code PrivacyPolicy} solved the fiscal-anchor
     * arithmetic for the submission instant before calling: a granted claim is eligible once it was submitted
     * before {@code grantedSubmittedBefore}, and an ungranted one once it was submitted before
     * {@code ungrantedSubmittedBefore}. A pending claim is never selected.
     *
     * <p>Idempotent by construction: the selection is "not yet purged", so a pass that crashes mid-way redoes only
     * what it did not commit, and a pass with nothing eligible performs an index scan and no writes.
     *
     * @return the claim ids whose evidence this call destroyed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> purgeEligible(TenantId tenant, Instant grantedSubmittedBefore,
            Instant ungrantedSubmittedBefore, Instant now, int limit) {
        List<ClaimRecord> eligible = jdbc.sql(CLAIM_COLUMNS + """
                 where c.restaurant_id = :tenant
                   and c.evidence_purged_at is null
                   -- The granted bound is exclusive and the ungranted one is not, deliberately: the first is a
                   -- fiscal anchor, and a claim submitted exactly at the start of a year belongs to that year
                   -- rather than the one before it; the second is a plain ninety days from the submission, and
                   -- PrivacyPolicy.purgeable calls that instant purgeable, which is also the date a refused
                   -- deletion request is told to come back on.
                   and ((c.status = 'VERIFIED' and c.submitted_at < :grantedBefore)
                        or (c.status in ('REJECTED', 'CANCELLED') and c.submitted_at <= :ungrantedBefore))
                 order by c.submitted_at, c.id
                 limit :limit
                """)
                .param("tenant", tenant.value())
                .param("grantedBefore", grantedSubmittedBefore.atOffset(ZoneOffset.UTC))
                .param("ungrantedBefore", ungrantedSubmittedBefore.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .query(ClaimEvidenceCustody::claimRecord)
                .list();
        List<UUID> purged = new java.util.ArrayList<>(eligible.size());
        for (ClaimRecord claim : eligible) {
            if (destroyEvidence(tenant, claim.claimId(), PurgeReason.RETENTION, now)) {
                audit.recordSystem(tenant, AuditEvent.CLAIM_EVIDENCE_PURGED, claim.claimId(), null,
                        purgeDetails(claim, "SCHEDULED", null));
                purged.add(claim.claimId());
            }
        }
        return List.copyOf(purged);
    }

    /**
     * Destroys the evidence of the named claims because a verified data subject asked and every statutory period
     * had already passed. It is the same write the job performs, audited as the administrator's own act with
     * {@code trigger = REQUEST}, because it was one.
     *
     * @return the claim ids whose evidence this call destroyed, which excludes any the job purged first
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> purgeOnRequest(TenantId tenant, List<UUID> claimIds, UUID requestId, Instant now) {
        List<UUID> purged = new java.util.ArrayList<>(claimIds.size());
        for (ClaimRecord claim : claimsByIds(tenant, claimIds)) {
            if (destroyEvidence(tenant, claim.claimId(), PurgeReason.REQUEST, now)) {
                audit.record(AuditEvent.CLAIM_EVIDENCE_PURGED, claim.claimId(), null,
                        purgeDetails(claim, "REQUEST", requestId));
                purged.add(claim.claimId());
            }
        }
        return List.copyOf(purged);
    }

    /**
     * Nulls the six evidence columns together and stamps the purge, which is shape one of the replaced trigger. The
     * {@code evidence_purged_at is null} predicate is what makes the write idempotent and what makes a race between
     * the job and a request harmless: the loser purges nothing and the outcome it asked for still holds.
     *
     * @return true when this call was the one that destroyed the evidence
     */
    private boolean destroyEvidence(TenantId tenant, UUID claimId, PurgeReason reason, Instant now) {
        return jdbc.sql("""
                update statutory_claims
                   set customer_name_key_version = null,
                       customer_name_nonce = null,
                       customer_name_ciphertext = null,
                       id_reference_key_version = null,
                       id_reference_nonce = null,
                       id_reference_ciphertext = null,
                       evidence_purged_at = :now,
                       evidence_purge_reason = :reason
                 where restaurant_id = :tenant and id = :claimId and evidence_purged_at is null
                """)
                .param("tenant", tenant.value())
                .param("claimId", claimId)
                .param("reason", reason.name())
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update() == 1;
    }

    // ----------------------------------------------------------------------------------------- correction

    /**
     * Rewrites the claimant's name in place and records the correction. No receipt, report or amount reads the
     * name and the staff receipt copy reads it live, so re-sealing the column is the whole of the change, and it is
     * shape two of the replaced trigger.
     *
     * @throws IllegalStateException when the claim's evidence has already been purged, which the caller refuses
     *         before asking
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void rewriteName(TenantId tenant, UUID claimId, UUID requestId, String correctedName, UUID actor,
            Instant now) {
        EncryptedValue sealed = cipher.sealName(tenant, claimId, correctedName);
        int updated = jdbc.sql("""
                update statutory_claims
                   set customer_name_key_version = :keyVersion,
                       customer_name_nonce = :nonce,
                       customer_name_ciphertext = :ciphertext,
                       evidence_corrected_at = :now
                 where restaurant_id = :tenant and id = :claimId and evidence_purged_at is null
                """)
                .param("tenant", tenant.value())
                .param("claimId", claimId)
                .param("keyVersion", sealed.keyVersion())
                .param("nonce", sealed.nonce())
                .param("ciphertext", sealed.ciphertext())
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();
        if (updated != 1) {
            throw new IllegalStateException("The claim's evidence is no longer available to correct");
        }
        recordCorrection(tenant, claimId, requestId, CorrectionField.CUSTOMER_NAME, correctedName, actor, now);
    }

    /**
     * Records a corrected identification number against the claim without touching the number the counter
     * accepted. The number is the evidence that the discount was lawfully granted, so rewriting it would restate
     * the basis of a filed deduction; annotation is the standard resolution of rectification against an immutable
     * record, and it answers the data subject honestly — the dispute is on the record.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void annotateIdReference(TenantId tenant, UUID claimId, UUID requestId, String correctedValue,
            UUID actor, Instant now) {
        int updated = jdbc.sql("""
                update statutory_claims
                   set evidence_annotated_at = :now
                 where restaurant_id = :tenant and id = :claimId
                """)
                .param("tenant", tenant.value())
                .param("claimId", claimId)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();
        if (updated != 1) {
            throw new IllegalStateException("The claim is no longer available to annotate");
        }
        recordCorrection(tenant, claimId, requestId, CorrectionField.ID_REFERENCE, correctedValue, actor, now);
    }

    /** The correction row itself, holding the new value sealed. The previous value is never stored in clear. */
    private void recordCorrection(TenantId tenant, UUID claimId, UUID requestId, CorrectionField field,
            String value, UUID actor, Instant now) {
        EncryptedValue sealed = cipher.sealCorrection(tenant, claimId, value);
        jdbc.sql("""
                insert into claim_evidence_corrections (
                    id, restaurant_id, claim_id, request_id, field, value_key_version, value_nonce,
                    value_ciphertext, applied, corrected_by, created_at)
                values (
                    :id, :tenant, :claimId, :requestId, :field, :keyVersion, :nonce, :ciphertext, :applied,
                    :actor, :now)
                """)
                .param("id", UUID.randomUUID())
                .param("tenant", tenant.value())
                .param("claimId", claimId)
                .param("requestId", requestId)
                .param("field", field.name())
                .param("keyVersion", sealed.keyVersion())
                .param("nonce", sealed.nonce())
                .param("ciphertext", sealed.ciphertext())
                .param("applied", field == CorrectionField.CUSTOMER_NAME)
                .param("actor", actor)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();
        LOG.info("A claim evidence correction was recorded field={} applied={}", field,
                field == CorrectionField.CUSTOMER_NAME);
    }

    // ---------------------------------------------------------------------------------------------- shared

    private long count(String sql, TenantId tenant) {
        return jdbc.sql(sql).param("tenant", tenant.value()).query(Long.class).single();
    }

    private record Sealed(EncryptedValue name, EncryptedValue idReference) {
    }

    private record Amounts(long discountCentavos, long payableCentavos) {
    }

    private Sealed sealedEvidence(TenantId tenant, UUID claimId) {
        return jdbc.sql("""
                select customer_name_key_version, customer_name_nonce, customer_name_ciphertext,
                       id_reference_key_version, id_reference_nonce, id_reference_ciphertext
                  from statutory_claims
                 where restaurant_id = :tenant and id = :claimId
                """)
                .param("tenant", tenant.value())
                .param("claimId", claimId)
                .query((row, number) -> new Sealed(
                        sealedValue(row.getObject("customer_name_key_version", Integer.class),
                                row.getBytes("customer_name_nonce"), row.getBytes("customer_name_ciphertext")),
                        sealedValue(row.getObject("id_reference_key_version", Integer.class),
                                row.getBytes("id_reference_nonce"), row.getBytes("id_reference_ciphertext"))))
                .single();
    }

    private static EncryptedValue sealedValue(Integer keyVersion, byte[] nonce, byte[] ciphertext) {
        return ciphertext == null ? null : new EncryptedValue(keyVersion, nonce, ciphertext);
    }

    /**
     * The amounts the claim settled at, from its newest final calculation, falling back to the provisional one a
     * claim that was never decided still points at. The pack states what the sale was, which is the other half of
     * answering "what do you hold about me".
     */
    private Amounts amounts(TenantId tenant, UUID claimId) {
        return jdbc.sql("""
                select discount_centavos, payable_centavos
                  from calculation_snapshots
                 where restaurant_id = :tenant and claim_id = :claimId
                 order by provisional, created_at desc
                 limit 1
                """)
                .param("tenant", tenant.value())
                .param("claimId", claimId)
                .query((row, number) -> new Amounts(row.getLong("discount_centavos"),
                        row.getLong("payable_centavos")))
                .optional()
                .orElse(new Amounts(0, 0));
    }

    private static ClaimRecord claimRecord(java.sql.ResultSet row, int number) throws java.sql.SQLException {
        return new ClaimRecord(row.getObject("id", UUID.class),
                StatutoryClaimType.valueOf(row.getString("claim_type")),
                StatutoryClaimStatus.valueOf(row.getString("status")),
                row.getString("id_type"), row.getString("id_reference_masked"),
                instant(row, "submitted_at"), instant(row, "decided_at"),
                row.getObject("decided_by", UUID.class), row.getString("rejection_reason"),
                instant(row, "evidence_purged_at"),
                instant(row, "evidence_corrected_at"),
                instant(row, "evidence_annotated_at"),
                row.getString("order_number"), row.getString("document_number"));
    }

    private static java.time.OffsetDateTime startOfBusinessDay(LocalDate day) {
        return day.atStartOfDay(ph.quickdish.api.common.time.BusinessZone.ID).toOffsetDateTime();
    }

    /**
     * One {@code timestamptz} as an instant, or null. The driver cannot hand back an {@link Instant} directly —
     * {@code getObject(column, Instant.class)} throws "conversion not supported" at the first row — so every
     * timestamp in this file is read as an {@code OffsetDateTime} first, which is the house convention.
     */
    private static Instant instant(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        java.time.OffsetDateTime value = row.getObject(column, java.time.OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static AuditDetails purgeDetails(ClaimRecord claim, String trigger, UUID requestId) {
        return AuditDetails.of(AuditEvent.CLAIM_EVIDENCE_PURGED)
                .text("claimStatus", claim.status().name())
                .text("submittedAt", claim.submittedAt().toString())
                .text("trigger", trigger)
                .id("requestId", requestId)
                .build();
    }
}
