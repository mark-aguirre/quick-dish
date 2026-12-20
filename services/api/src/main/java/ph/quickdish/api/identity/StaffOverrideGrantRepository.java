package ph.quickdish.api.identity;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Tenant-scoped access to manager override grants. As with credential and refresh tokens there is deliberately no
 * lookup by digest alone: a digest is only ever searched together with the restaurant id from the caller's token,
 * so a grant cannot be matched or spent across tenants. Marker {@link Repository}, so no unscoped
 * findById/findAll/deleteById is inherited.
 */
public interface StaffOverrideGrantRepository extends Repository<StaffOverrideGrant, UUID> {

    StaffOverrideGrant save(StaffOverrideGrant grant);

    /**
     * Saves a grant and writes it to the database now, rather than at the end of the transaction.
     *
     * <p>It is what the minting path needs: the audit row that records the approval names the grant through
     * {@code audit_events_override_grant_fk}, and the trail is written with plain SQL in the same transaction, so
     * a grant still sitting in Hibernate's first-level cache is a grant the foreign key cannot see.
     */
    StaffOverrideGrant saveAndFlush(StaffOverrideGrant grant);

    Optional<StaffOverrideGrant> findByIdAndRestaurantId(UUID id, UUID restaurantId);

    /**
     * Finds a grant of the restaurant by digest and locks its row until the transaction ends, so two simultaneous
     * attempts to spend one grant are serialised and the second sees the first one's {@code consumed_at}.
     *
     * <p>The lock is {@code for no key update} rather than {@code for update} on purpose: {@code audit_events} has
     * a foreign key to this table, so inserting the audit row that names the grant takes {@code FOR KEY SHARE} on
     * it, which {@code FOR UPDATE} would block. The refusal row is written from a second database session that the
     * outer transaction is waiting on, so the conflict would not deadlock-detect — it would hang to
     * {@code lock_timeout}. A key-preserving lock still serialises two consumers, because both update
     * {@code consumed_at}.
     */
    @Query(value = """
            select * from staff_override_grants
            where restaurant_id = :restaurantId and token_hash = :tokenHash
            for no key update
            """, nativeQuery = true)
    Optional<StaffOverrideGrant> lockByRestaurantIdAndTokenHash(
            @Param("restaurantId") UUID restaurantId, @Param("tokenHash") byte[] tokenHash);
}
