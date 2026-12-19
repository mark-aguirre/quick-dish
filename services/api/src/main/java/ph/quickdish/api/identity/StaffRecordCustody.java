package ph.quickdish.api.identity;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * Custody of what this product holds about a member of the team: their own record as an access request answers it,
 * the access-change history the retention policy destroys, and the pseudonymisation that answers an erasure
 * request.
 *
 * <p>It is the port the privacy program writes staff rows through, because a write to another feature's table is
 * the coupling the module boundary exists to stop.
 *
 * <p><strong>Erasure keeps the row.</strong> Every actor reference in the product is a composite foreign key to
 * {@code staff_users} with {@code on delete restrict}, and the trail's value is that it names who acted. A
 * deactivated member's name and address are what the Act asks about; their identifier is what the trail needs. So
 * the email becomes an unreachable {@code .invalid} tombstone — the domain RFC 2606 reserves for exactly this, so
 * it can never be a deliverable address — the display name becomes a label, the password is cleared, and the id,
 * the roles and every audit, shift, movement and claim-decision reference stay intact.
 */
@Service
public class StaffRecordCustody {

    private static final Logger LOG = LoggerFactory.getLogger(StaffRecordCustody.class);

    /** What a pseudonymised member's display name becomes. It names a role, not a person. */
    static final String ERASED_DISPLAY_NAME = "Former team member";

    /** Reserved by RFC 2606, so the tombstone address can never reach anybody. */
    private static final String ERASED_EMAIL_DOMAIN = "@quickdish.invalid";

    /** The stable slug a client branches on when a member cannot be erased yet. */
    private static final String NOT_ERASABLE = "staff-not-erasable";

    private final StaffUserRepository users;
    private final JdbcClient jdbc;

    StaffRecordCustody(StaffUserRepository users, JdbcClient jdbc) {
        this.users = users;
        this.jdbc = jdbc;
    }

    /** One member's own record, as a staff access request is answered about it. */
    public record StaffRecord(UUID staffId, String displayName, String email, StaffMemberStatus status,
            List<String> roles, Instant createdAt, Instant deactivatedAt) {
        public StaffRecord {
            roles = List.copyOf(roles);
        }
    }

    /** One recorded change to a member's access, as the pack lists it. */
    public record RoleChange(StaffChangeAction action, List<String> previousRoles, List<String> newRoles,
            Instant changedAt) {
    }

    /** The member an access or erasure request is about, or empty when no such member is on this team. */
    @Transactional(readOnly = true)
    public Optional<StaffRecord> findMember(TenantId tenant, UUID staffId) {
        return users.findByIdAndRestaurantId(staffId, tenant.value()).map(member -> new StaffRecord(
                member.getId(), member.getDisplayName(), member.getEmail(), member.getStatus(),
                List.of(member.getRoles()), member.getCreatedAt(),
                member.getStatus() == StaffMemberStatus.DEACTIVATED ? member.getUpdatedAt() : null));
    }

    /**
     * Every recorded change to this member's access, oldest first, which is the history an access request about a
     * team member is mostly asking for.
     */
    @Transactional(readOnly = true)
    public List<RoleChange> roleHistory(TenantId tenant, UUID staffId) {
        return jdbc.sql("""
                select action, previous_roles, new_roles, created_at
                  from staff_change_events
                 where restaurant_id = :tenant and subject_user_id = :staffId
                 order by created_at, id
                """)
                .param("tenant", tenant.value())
                .param("staffId", staffId)
                .query((row, number) -> new RoleChange(StaffChangeAction.valueOf(row.getString("action")),
                        roles(row.getArray("previous_roles")), roles(row.getArray("new_roles")),
                        instant(row, "created_at")))
                .list();
    }

    /**
     * Destroys this restaurant's access-change history older than {@code before}, oldest first and bounded.
     *
     * <p>No audit row: this is a policy outcome over a whole table rather than an act on a subject, the count is
     * logged, and {@code audit_events} carries the same staff acts under their own names anyway.
     *
     * @return how many rows this call deleted
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int purgeChangeEvents(TenantId tenant, Instant before, int limit) {
        return jdbc.sql("""
                delete from staff_change_events
                 where ctid in (
                     select ctid from staff_change_events
                      where restaurant_id = :tenant and created_at < :before
                      order by created_at
                      limit :limit)
                """)
                .param("tenant", tenant.value())
                .param("before", before.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .update();
    }

    /**
     * Pseudonymises a deactivated member and keeps the row. Idempotent: a member already erased is left as they
     * are, so a replayed fulfilment does not mint a second tombstone address.
     *
     * @return true when this call performed the erasure
     * @throws ApiProblemException 404 when no such member is on this team; 409 {@code staff-not-erasable} when the
     *         member can still sign in, because erasing somebody who is still working is not a privacy request
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean erase(TenantId tenant, UUID staffId) {
        StaffUser member = users.findByIdAndRestaurantId(staffId, tenant.value())
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND,
                        "The requested resource was not found."));
        if (member.getStatus() != StaffMemberStatus.DEACTIVATED) {
            LOG.info("Staff erasure refused: the member still has access status={}", member.getStatus());
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "Deactivate this member before erasing their personal data.", NOT_ERASABLE);
        }
        if (member.getEmail().endsWith(ERASED_EMAIL_DOMAIN)) {
            return false;
        }
        // The uuid keeps staff_users_restaurant_email_key satisfiable, so a second erasure in the same restaurant
        // cannot collide with the first.
        member.pseudonymise("erased+" + UUID.randomUUID() + ERASED_EMAIL_DOMAIN, ERASED_DISPLAY_NAME);
        users.save(member);
        LOG.info("Staff personal data erased memberId={}", staffId);
        return true;
    }

    /** Null, not an empty list: an invitation records no role sets at all, and saying it recorded none is wrong. */
    private static List<String> roles(java.sql.Array stored) throws java.sql.SQLException {
        return stored == null ? null : List.of((String[]) stored.getArray());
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