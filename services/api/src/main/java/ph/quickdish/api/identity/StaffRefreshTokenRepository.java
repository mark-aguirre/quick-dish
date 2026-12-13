package ph.quickdish.api.identity;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Tenant-scoped access to refresh tokens. There is deliberately no lookup by token hash alone: a hash is
 * only ever searched together with the restaurant id resolved from the request's restaurant slug, so a
 * token cannot be matched, consumed or revoked across tenants. Marker {@link Repository} again, so no
 * unscoped findById/findAll/deleteById is inherited.
 */
public interface StaffRefreshTokenRepository extends Repository<StaffRefreshToken, UUID> {
    StaffRefreshToken save(StaffRefreshToken token);

    /**
     * Finds a token of the restaurant and locks its row until the transaction ends, so two concurrent
     * refreshes of the same token are serialized and the second one sees the first one's use.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<StaffRefreshToken> findByRestaurantIdAndTokenHash(UUID restaurantId, byte[] tokenHash);

    /** Revokes every still-valid token of one session family in the restaurant; returns how many. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StaffRefreshToken t set t.revokedAt = :now "
            + "where t.restaurantId = :restaurantId and t.familyId = :familyId and t.revokedAt is null")
    int revokeFamilyByRestaurantId(
            @Param("restaurantId") UUID restaurantId, @Param("familyId") UUID familyId, @Param("now") Instant now);

    /**
     * Revokes every still-valid token of one staff member, in every family: the whole-account counterpart of the
     * family revocation above. Used when a member is deactivated, has their roles changed, or completes a password
     * reset, so no session can outlive the decision. Returns how many sessions were ended.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StaffRefreshToken t set t.revokedAt = :now "
            + "where t.restaurantId = :restaurantId and t.userId = :userId and t.revokedAt is null")
    int revokeByRestaurantIdAndUserId(
            @Param("restaurantId") UUID restaurantId, @Param("userId") UUID userId, @Param("now") Instant now);
}
